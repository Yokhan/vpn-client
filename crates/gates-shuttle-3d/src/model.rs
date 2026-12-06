use bytemuck::{Pod, Zeroable};
use glam::{Mat3, Mat4, Vec3};
use gltf::image::Format as ImageFormat;

/// Standardized Y-up glTF coordinate convention for GATES Shuttle:
/// - Nose points along `+Y` (upward on screen)
/// - Tail / Twin nozzles point along `-Y` (downward on screen)
/// - Dorsal spine faces `+Z` (toward viewer in default view)
/// - Belly heat-shield faces `-Z`
/// - Right wing `+X`, Left wing `-X`
pub const DEFAULT_EXHAUST_DIR: Vec3 = Vec3::new(0.0, -1.0, 0.0);

#[repr(C)]
#[derive(Copy, Clone, Debug, Pod, Zeroable)]
pub struct ShuttleVertex {
    pub position: [f32; 3],
    pub normal: [f32; 3],
    pub base_color: [f32; 4],
    pub metallic_roughness: [f32; 2],
    pub emissive: [f32; 3],
    pub uv: [f32; 2],
    pub tangent: [f32; 4], // xyz = MikkTSpace tangent, w = handedness (+1 or -1)
}

impl ShuttleVertex {
    pub const ATTRIBS: [wgpu::VertexAttribute; 7] = wgpu::vertex_attr_array![
        0 => Float32x3,
        1 => Float32x3,
        2 => Float32x4,
        3 => Float32x2,
        4 => Float32x3,
        5 => Float32x2,
        6 => Float32x4,
    ];

    pub fn desc() -> wgpu::VertexBufferLayout<'static> {
        wgpu::VertexBufferLayout {
            array_stride: std::mem::size_of::<ShuttleVertex>() as wgpu::BufferAddress,
            step_mode: wgpu::VertexStepMode::Vertex,
            attributes: &Self::ATTRIBS,
        }
    }
}

#[derive(Clone, Debug)]
pub struct RgbaImageData {
    pub width: u32,
    pub height: u32,
    pub pixels: Vec<u8>,
}

#[derive(Clone, Debug)]
pub struct ShuttleModel {
    pub vertices: Vec<ShuttleVertex>,
    pub indices: Vec<u32>,
    pub base_color_tex: Option<RgbaImageData>,
    pub normal_tex: Option<RgbaImageData>,
    pub orm_tex: Option<RgbaImageData>,
    pub normal_scale: f32,
    pub has_base_color_tex: bool,
    pub has_normal_tex: bool,
    pub has_orm_tex: bool,
    pub has_ao_tex: bool,
    pub emitter_l: Vec3,
    pub emitter_r: Vec3,
    pub exhaust_dir_l: Vec3,
    pub exhaust_dir_r: Vec3,
    pub norm_bounds_min: Vec3,
    pub norm_bounds_max: Vec3,
}

#[derive(Debug)]
pub enum ModelError {
    EmptyInput,
    GltfParse(String),
    EmptyMesh,
}

impl std::fmt::Display for ModelError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            ModelError::EmptyInput => write!(f, "GLB input slice is empty"),
            ModelError::GltfParse(e) => write!(f, "Failed to parse GLB: {e}"),
            ModelError::EmptyMesh => write!(f, "GLB contains no renderable triangle geometry"),
        }
    }
}

impl std::error::Error for ModelError {}

struct RawEmitter {
    pos: Vec3,
    exhaust_dir: Vec3,
}

#[derive(Default)]
struct TextureSlotSelection {
    base_color_img_idx: Option<usize>,
    normal_img_idx: Option<usize>,
    normal_scale: Option<f32>,
    mr_img_idx: Option<usize>,
    occ_img_idx: Option<usize>,
    occ_strength: Option<f32>,
}

impl ShuttleModel {
    pub fn from_glb_bytes(glb_bytes: &[u8]) -> Result<Self, ModelError> {
        if glb_bytes.is_empty() {
            return Err(ModelError::EmptyInput);
        }

        // Validate container header via Gltf::from_slice first for crisp error reporting.
        let _header_check =
            gltf::Gltf::from_slice(glb_bytes).map_err(|e| ModelError::GltfParse(e.to_string()))?;

        // Full in-memory decode (buffers + embedded textures if any).
        let (document, buffers, images) =
            gltf::import_slice(glb_bytes).map_err(|e| ModelError::GltfParse(e.to_string()))?;

        let mut vertices: Vec<ShuttleVertex> = Vec::new();
        let mut indices: Vec<u32> = Vec::new();
        let mut emitter_l: Option<RawEmitter> = None;
        let mut emitter_r: Option<RawEmitter> = None;
        let mut tex_slots = TextureSlotSelection::default();

        if let Some(scene) = document.default_scene().or_else(|| document.scenes().next()) {
            for root in scene.nodes() {
                walk_node(
                    &root,
                    Mat4::IDENTITY,
                    &buffers,
                    &mut vertices,
                    &mut indices,
                    &mut emitter_l,
                    &mut emitter_r,
                    &mut tex_slots,
                );
            }
        } else {
            // Fallback: traverse all root nodes directly if scene table is omitted.
            for node in document.nodes() {
                walk_node(
                    &node,
                    Mat4::IDENTITY,
                    &buffers,
                    &mut vertices,
                    &mut indices,
                    &mut emitter_l,
                    &mut emitter_r,
                    &mut tex_slots,
                );
            }
        }

        if vertices.is_empty() || indices.is_empty() {
            return Err(ModelError::EmptyMesh);
        }

        // Extract global embedded glTF 2.0 PBR textures (BaseColor, Tangent Normal, ORM)
        let base_color_tex = tex_slots
            .base_color_img_idx
            .and_then(|idx| images.get(idx))
            .and_then(convert_gltf_image_to_rgba8);

        let normal_tex = tex_slots
            .normal_img_idx
            .and_then(|idx| images.get(idx))
            .and_then(convert_gltf_image_to_rgba8);

        let normal_scale = tex_slots
            .normal_scale
            .filter(|v| v.is_finite() && *v > 0.0)
            .unwrap_or(1.0);

        let occ_strength = tex_slots
            .occ_strength
            .filter(|v| v.is_finite())
            .unwrap_or(1.0)
            .clamp(0.0, 1.0);

        let (orm_tex, has_ao_tex) = build_orm_texture(
            &images,
            tex_slots.mr_img_idx,
            tex_slots.occ_img_idx,
            occ_strength,
        );

        let has_base_color_tex = base_color_tex.is_some();
        let has_normal_tex = normal_tex.is_some();
        let has_orm_tex = orm_tex.is_some();

        // Compute exact 3D bounding box.
        let mut min_pt = Vec3::splat(f32::INFINITY);
        let mut max_pt = Vec3::splat(f32::NEG_INFINITY);
        for v in &vertices {
            let p = Vec3::from_array(v.position);
            min_pt = min_pt.min(p);
            max_pt = max_pt.max(p);
        }

        let center = (min_pt + max_pt) * 0.5;
        let mut max_radius_sq: f32 = 0.0;
        for v in &vertices {
            let d = Vec3::from_array(v.position) - center;
            max_radius_sq = max_radius_sq.max(d.length_squared());
        }
        let max_radius = max_radius_sq.sqrt();
        let scale = if max_radius > 1e-6 {
            1.0 / max_radius
        } else {
            1.0
        };

        // Normalize all vertices cleanly into radius ~1.0 centered at (0, 0, 0).
        for v in &mut vertices {
            let norm_p = (Vec3::from_array(v.position) - center) * scale;
            v.position = norm_p.to_array();
        }

        let norm_bounds_min = (min_pt - center) * scale;
        let norm_bounds_max = (max_pt - center) * scale;

        // Transform named nozzle emitters with the exact same normalization offset & scale.
        let (final_l, dir_l) = match emitter_l {
            Some(e) => ((e.pos - center) * scale, e.exhaust_dir),
            None => {
                let x_off = ((norm_bounds_max.x - norm_bounds_min.x) * 0.14).max(0.08);
                let z_mid = (norm_bounds_min.z + norm_bounds_max.z) * 0.5;
                (
                    Vec3::new(-x_off, norm_bounds_min.y, z_mid),
                    DEFAULT_EXHAUST_DIR,
                )
            }
        };

        let (final_r, dir_r) = match emitter_r {
            Some(e) => ((e.pos - center) * scale, e.exhaust_dir),
            None => {
                let x_off = ((norm_bounds_max.x - norm_bounds_min.x) * 0.14).max(0.08);
                let z_mid = (norm_bounds_min.z + norm_bounds_max.z) * 0.5;
                (
                    Vec3::new(x_off, norm_bounds_min.y, z_mid),
                    DEFAULT_EXHAUST_DIR,
                )
            }
        };

        Ok(Self {
            vertices,
            indices,
            base_color_tex,
            normal_tex,
            orm_tex,
            normal_scale,
            has_base_color_tex,
            has_normal_tex,
            has_orm_tex,
            has_ao_tex,
            emitter_l: final_l,
            emitter_r: final_r,
            exhaust_dir_l: dir_l,
            exhaust_dir_r: dir_r,
            norm_bounds_min,
            norm_bounds_max,
        })
    }
}

#[allow(clippy::too_many_arguments)]
fn walk_node(
    node: &gltf::Node,
    parent_transform: Mat4,
    buffers: &[gltf::buffer::Data],
    out_vertices: &mut Vec<ShuttleVertex>,
    out_indices: &mut Vec<u32>,
    emitter_l: &mut Option<RawEmitter>,
    emitter_r: &mut Option<RawEmitter>,
    tex_slots: &mut TextureSlotSelection,
) {
    let local = Mat4::from_cols_array_2d(&node.transform().matrix());
    let world = parent_transform * local;

    if let Some(raw_name) = node.name() {
        let name = raw_name.trim();
        let is_left = name == "NozzleEmitter_L" || name.eq_ignore_ascii_case("NozzleEmitter_L");
        let is_right = name == "NozzleEmitter_R" || name.eq_ignore_ascii_case("NozzleEmitter_R");
        if is_left || is_right {
            let pos = world.transform_point3(Vec3::ZERO);
            let candidate_dir = world
                .transform_vector3(DEFAULT_EXHAUST_DIR)
                .normalize_or(DEFAULT_EXHAUST_DIR);
            // Respect intentional subtle canting along -Y, guard against CAD empty axis flips.
            let exhaust_dir = if candidate_dir.y < -0.5 {
                candidate_dir
            } else {
                DEFAULT_EXHAUST_DIR
            };
            let emitter = RawEmitter { pos, exhaust_dir };
            if is_left && (emitter_l.is_none() || name == "NozzleEmitter_L") {
                *emitter_l = Some(emitter);
            } else if is_right && (emitter_r.is_none() || name == "NozzleEmitter_R") {
                *emitter_r = Some(emitter);
            }
        }
    }

    if let Some(mesh) = node.mesh() {
        extract_mesh(&mesh, world, buffers, out_vertices, out_indices, tex_slots);
    }

    for child in node.children() {
        walk_node(
            &child,
            world,
            buffers,
            out_vertices,
            out_indices,
            emitter_l,
            emitter_r,
            tex_slots,
        );
    }
}

fn extract_mesh(
    mesh: &gltf::Mesh,
    world: Mat4,
    buffers: &[gltf::buffer::Data],
    out_vertices: &mut Vec<ShuttleVertex>,
    out_indices: &mut Vec<u32>,
    tex_slots: &mut TextureSlotSelection,
) {
    let linear_3x3 = Mat3::from_mat4(world);
    let det = linear_3x3.determinant();
    let flip_winding = det < 0.0;
    let normal_mat = if det.abs() > 1e-8 {
        linear_3x3.inverse().transpose()
    } else {
        linear_3x3
    };

    for primitive in mesh.primitives() {
        let mode = primitive.mode();
        if mode != gltf::mesh::Mode::Triangles
            && mode != gltf::mesh::Mode::TriangleStrip
            && mode != gltf::mesh::Mode::TriangleFan
        {
            continue;
        }

        let reader = primitive.reader(|buf| buffers.get(buf.index()).map(|d| d.0.as_slice()));
        let Some(pos_iter) = reader.read_positions() else {
            continue;
        };
        let raw_positions: Vec<[f32; 3]> = pos_iter.collect();
        if raw_positions.is_empty() {
            continue;
        }

        let raw_normals: Option<Vec<[f32; 3]>> = reader.read_normals().map(|it| it.collect());
        let raw_colors: Option<Vec<[f32; 4]>> = reader
            .read_colors(0)
            .map(|c| c.into_rgba_f32().collect());
        let raw_uvs: Option<Vec<[f32; 2]>> = reader
            .read_tex_coords(0)
            .map(|uv| uv.into_f32().collect());
        let raw_tangents: Option<Vec<[f32; 4]>> = reader.read_tangents().map(|it| it.collect());

        let material = primitive.material();
        let pbr = material.pbr_metallic_roughness();
        let mat_base_color = pbr.base_color_factor();
        let metallic = pbr.metallic_factor().clamp(0.0, 1.0);
        let roughness = pbr.roughness_factor().clamp(0.0, 1.0);
        let emissive = material.emissive_factor();

        // Capture embedded glTF 2.0 texture slots from the first textured material in scene order
        if tex_slots.base_color_img_idx.is_none() {
            if let Some(info) = pbr.base_color_texture() {
                tex_slots.base_color_img_idx = Some(info.texture().source().index());
            }
        }
        if tex_slots.normal_img_idx.is_none() {
            if let Some(info) = material.normal_texture() {
                tex_slots.normal_img_idx = Some(info.texture().source().index());
                tex_slots.normal_scale = Some(info.scale());
            }
        }
        if tex_slots.mr_img_idx.is_none() {
            if let Some(info) = pbr.metallic_roughness_texture() {
                tex_slots.mr_img_idx = Some(info.texture().source().index());
            }
        }
        if tex_slots.occ_img_idx.is_none() {
            if let Some(info) = material.occlusion_texture() {
                tex_slots.occ_img_idx = Some(info.texture().source().index());
                tex_slots.occ_strength = Some(info.strength());
            }
        }

        // Read indices and normalize TriangleStrip / TriangleFan into triangle lists.
        let raw_idx: Vec<u32> = match reader.read_indices() {
            Some(iter) => iter.into_u32().collect(),
            None => (0..raw_positions.len() as u32).collect(),
        };

        let mut tri_indices: Vec<[u32; 3]> = Vec::new();
        match mode {
            gltf::mesh::Mode::Triangles => {
                for chunk in raw_idx.chunks_exact(3) {
                    tri_indices.push([chunk[0], chunk[1], chunk[2]]);
                }
            }
            gltf::mesh::Mode::TriangleStrip => {
                if raw_idx.len() >= 3 {
                    for i in 0..(raw_idx.len() - 2) {
                        if i % 2 == 0 {
                            tri_indices.push([raw_idx[i], raw_idx[i + 1], raw_idx[i + 2]]);
                        } else {
                            tri_indices.push([raw_idx[i + 1], raw_idx[i], raw_idx[i + 2]]);
                        }
                    }
                }
            }
            gltf::mesh::Mode::TriangleFan => {
                if raw_idx.len() >= 3 {
                    let root = raw_idx[0];
                    for i in 1..(raw_idx.len() - 1) {
                        tri_indices.push([root, raw_idx[i], raw_idx[i + 1]]);
                    }
                }
            }
            _ => {}
        }

        if tri_indices.is_empty() {
            continue;
        }

        let make_color = |vi: usize| -> [f32; 4] {
            let mut c = mat_base_color;
            if let Some(ref vc) = raw_colors {
                if let Some(vcol) = vc.get(vi) {
                    c[0] *= vcol[0];
                    c[1] *= vcol[1];
                    c[2] *= vcol[2];
                    c[3] *= vcol[3];
                }
            }
            c
        };

        let make_uv = |vi: usize| -> [f32; 2] {
            raw_uvs
                .as_ref()
                .and_then(|u| u.get(vi).copied())
                .unwrap_or([0.0, 0.0])
        };

        if let Some(ref normals) = raw_normals {
            // Indexed smooth/split vertices directly from glTF.
            let base_v = out_vertices.len() as u32;
            for vi in 0..raw_positions.len() {
                let wp = world.transform_point3(Vec3::from_array(raw_positions[vi]));
                let raw_n = normals.get(vi).copied().unwrap_or([0.0, 0.0, 1.0]);
                let wn = (normal_mat * Vec3::from_array(raw_n)).normalize_or(Vec3::Z);
                let raw_t = raw_tangents.as_ref().and_then(|t| t.get(vi).copied());
                let tangent = compute_vertex_tangent(raw_t, wn, normal_mat, flip_winding);
                out_vertices.push(ShuttleVertex {
                    position: wp.to_array(),
                    normal: wn.to_array(),
                    base_color: make_color(vi),
                    metallic_roughness: [metallic, roughness],
                    emissive,
                    uv: make_uv(vi),
                    tangent,
                });
            }

            let v_count = raw_positions.len() as u32;
            for mut tri in tri_indices {
                if tri[0] >= v_count || tri[1] >= v_count || tri[2] >= v_count {
                    continue;
                }
                if flip_winding {
                    tri.swap(1, 2);
                }
                out_indices.push(base_v + tri[0]);
                out_indices.push(base_v + tri[1]);
                out_indices.push(base_v + tri[2]);
            }
        } else {
            // Primitive lacks normals: generate crisp per-face normals.
            let v_count = raw_positions.len() as u32;
            for mut tri in tri_indices {
                if tri[0] >= v_count || tri[1] >= v_count || tri[2] >= v_count {
                    continue;
                }
                if flip_winding {
                    tri.swap(1, 2);
                }
                let p0 = world.transform_point3(Vec3::from_array(raw_positions[tri[0] as usize]));
                let p1 = world.transform_point3(Vec3::from_array(raw_positions[tri[1] as usize]));
                let p2 = world.transform_point3(Vec3::from_array(raw_positions[tri[2] as usize]));
                let face_n = (p1 - p0).cross(p2 - p0).normalize_or(Vec3::Z);

                let base_v = out_vertices.len() as u32;
                let pts = [p0, p1, p2];
                for k in 0..3 {
                    let vi = tri[k] as usize;
                    let raw_t = raw_tangents.as_ref().and_then(|t| t.get(vi).copied());
                    let tangent = compute_vertex_tangent(raw_t, face_n, normal_mat, flip_winding);
                    out_vertices.push(ShuttleVertex {
                        position: pts[k].to_array(),
                        normal: face_n.to_array(),
                        base_color: make_color(vi),
                        metallic_roughness: [metallic, roughness],
                        emissive,
                        uv: make_uv(vi),
                        tangent,
                    });
                }
                out_indices.push(base_v);
                out_indices.push(base_v + 1);
                out_indices.push(base_v + 2);
            }
        }
    }
}

fn fallback_tangent(n: Vec3) -> [f32; 4] {
    let ref_axis = if n.y.abs() < 0.99 { Vec3::Y } else { Vec3::X };
    let t = ref_axis.cross(n).normalize_or(Vec3::X);
    [t.x, t.y, t.z, 1.0]
}

fn compute_vertex_tangent(
    raw_tangent: Option<[f32; 4]>,
    world_normal: Vec3,
    normal_mat: Mat3,
    flip_winding: bool,
) -> [f32; 4] {
    let Some(rt) = raw_tangent else {
        return fallback_tangent(world_normal);
    };
    let t_vec = Vec3::new(rt[0], rt[1], rt[2]);
    if !t_vec.is_finite() || t_vec.length_squared() < 1e-10 {
        return fallback_tangent(world_normal);
    }
    let wt_raw = normal_mat * t_vec;
    let wt_ortho = wt_raw - world_normal * wt_raw.dot(world_normal);
    if wt_ortho.length_squared() < 1e-10 {
        return fallback_tangent(world_normal);
    }
    let wt = wt_ortho.normalize();
    let base_w = if rt[3] < 0.0 { -1.0 } else { 1.0 };
    let handedness = if flip_winding { -base_w } else { base_w };
    [wt.x, wt.y, wt.z, handedness]
}

fn convert_gltf_image_to_rgba8(img: &gltf::image::Data) -> Option<RgbaImageData> {
    if img.width == 0 || img.height == 0 {
        return None;
    }
    let pixel_count = (img.width as usize).checked_mul(img.height as usize)?;
    let mut out = Vec::with_capacity(pixel_count.checked_mul(4)?);

    match img.format {
        ImageFormat::R8G8B8A8 => {
            if img.pixels.len() < pixel_count * 4 {
                return None;
            }
            out.extend_from_slice(&img.pixels[..pixel_count * 4]);
        }
        ImageFormat::R8G8B8 => {
            if img.pixels.len() < pixel_count * 3 {
                return None;
            }
            for chunk in img.pixels[..pixel_count * 3].chunks_exact(3) {
                out.extend_from_slice(&[chunk[0], chunk[1], chunk[2], 255]);
            }
        }
        ImageFormat::R8G8 => {
            if img.pixels.len() < pixel_count * 2 {
                return None;
            }
            for chunk in img.pixels[..pixel_count * 2].chunks_exact(2) {
                out.extend_from_slice(&[chunk[0], chunk[1], 0, 255]);
            }
        }
        ImageFormat::R8 => {
            if img.pixels.len() < pixel_count {
                return None;
            }
            for &v in &img.pixels[..pixel_count] {
                out.extend_from_slice(&[v, v, v, 255]);
            }
        }
        ImageFormat::R16G16B16A16 => {
            if img.pixels.len() < pixel_count * 8 {
                return None;
            }
            for chunk in img.pixels[..pixel_count * 8].chunks_exact(8) {
                let r = u16::from_le_bytes([chunk[0], chunk[1]]) >> 8;
                let g = u16::from_le_bytes([chunk[2], chunk[3]]) >> 8;
                let b = u16::from_le_bytes([chunk[4], chunk[5]]) >> 8;
                let a = u16::from_le_bytes([chunk[6], chunk[7]]) >> 8;
                out.extend_from_slice(&[r as u8, g as u8, b as u8, a as u8]);
            }
        }
        ImageFormat::R16G16B16 => {
            if img.pixels.len() < pixel_count * 6 {
                return None;
            }
            for chunk in img.pixels[..pixel_count * 6].chunks_exact(6) {
                let r = u16::from_le_bytes([chunk[0], chunk[1]]) >> 8;
                let g = u16::from_le_bytes([chunk[2], chunk[3]]) >> 8;
                let b = u16::from_le_bytes([chunk[4], chunk[5]]) >> 8;
                out.extend_from_slice(&[r as u8, g as u8, b as u8, 255]);
            }
        }
        ImageFormat::R16G16 => {
            if img.pixels.len() < pixel_count * 4 {
                return None;
            }
            for chunk in img.pixels[..pixel_count * 4].chunks_exact(4) {
                let r = u16::from_le_bytes([chunk[0], chunk[1]]) >> 8;
                let g = u16::from_le_bytes([chunk[2], chunk[3]]) >> 8;
                out.extend_from_slice(&[r as u8, g as u8, 0, 255]);
            }
        }
        ImageFormat::R16 => {
            if img.pixels.len() < pixel_count * 2 {
                return None;
            }
            for chunk in img.pixels[..pixel_count * 2].chunks_exact(2) {
                let v = (u16::from_le_bytes([chunk[0], chunk[1]]) >> 8) as u8;
                out.extend_from_slice(&[v, v, v, 255]);
            }
        }
        ImageFormat::R32G32B32FLOAT => {
            if img.pixels.len() < pixel_count * 12 {
                return None;
            }
            for chunk in img.pixels[..pixel_count * 12].chunks_exact(12) {
                let r = f32_to_u8(f32::from_le_bytes([chunk[0], chunk[1], chunk[2], chunk[3]]));
                let g = f32_to_u8(f32::from_le_bytes([chunk[4], chunk[5], chunk[6], chunk[7]]));
                let b = f32_to_u8(f32::from_le_bytes([chunk[8], chunk[9], chunk[10], chunk[11]]));
                out.extend_from_slice(&[r, g, b, 255]);
            }
        }
        ImageFormat::R32G32B32A32FLOAT => {
            if img.pixels.len() < pixel_count * 16 {
                return None;
            }
            for chunk in img.pixels[..pixel_count * 16].chunks_exact(16) {
                let r = f32_to_u8(f32::from_le_bytes([chunk[0], chunk[1], chunk[2], chunk[3]]));
                let g = f32_to_u8(f32::from_le_bytes([chunk[4], chunk[5], chunk[6], chunk[7]]));
                let b = f32_to_u8(f32::from_le_bytes([chunk[8], chunk[9], chunk[10], chunk[11]]));
                let a = f32_to_u8(f32::from_le_bytes([
                    chunk[12], chunk[13], chunk[14], chunk[15],
                ]));
                out.extend_from_slice(&[r, g, b, a]);
            }
        }
    }

    Some(RgbaImageData {
        width: img.width,
        height: img.height,
        pixels: out,
    })
}

fn f32_to_u8(v: f32) -> u8 {
    if !v.is_finite() {
        return 0;
    }
    (v.clamp(0.0, 1.0) * 255.0 + 0.5) as u8
}

fn apply_occ_strength(raw_ao: u8, strength: f32) -> u8 {
    if (strength - 1.0).abs() < 1e-5 {
        return raw_ao;
    }
    let ao = raw_ao as f32 / 255.0;
    let effective = 1.0 + strength * (ao - 1.0);
    (effective.clamp(0.0, 1.0) * 255.0 + 0.5) as u8
}

fn sample_channel_bilinear(img: &RgbaImageData, u: f32, v: f32, channel: usize) -> u8 {
    let w = img.width as usize;
    let h = img.height as usize;
    let fx = (u.clamp(0.0, 1.0) * w as f32 - 0.5).clamp(0.0, (w - 1) as f32);
    let fy = (v.clamp(0.0, 1.0) * h as f32 - 0.5).clamp(0.0, (h - 1) as f32);
    let x0 = fx.floor() as usize;
    let y0 = fy.floor() as usize;
    let x1 = (x0 + 1).min(w - 1);
    let y1 = (y0 + 1).min(h - 1);
    let tx = fx - x0 as f32;
    let ty = fy - y0 as f32;

    let c00 = img.pixels[(y0 * w + x0) * 4 + channel] as f32;
    let c10 = img.pixels[(y0 * w + x1) * 4 + channel] as f32;
    let c01 = img.pixels[(y1 * w + x0) * 4 + channel] as f32;
    let c11 = img.pixels[(y1 * w + x1) * 4 + channel] as f32;

    let top = c00 + (c10 - c00) * tx;
    let bot = c01 + (c11 - c01) * tx;
    let val = top + (bot - top) * ty;
    (val.clamp(0.0, 255.0) + 0.5) as u8
}

/// Builds a unified RGBA8 ORM texture (`R = Occlusion/AO, G = Roughness, B = Metallic, A = 255`).
/// Returns `(Option<RgbaImageData>, has_ao_tex)`.
fn build_orm_texture(
    images: &[gltf::image::Data],
    mr_idx: Option<usize>,
    occ_idx: Option<usize>,
    occ_strength: f32,
) -> (Option<RgbaImageData>, bool) {
    match (mr_idx, occ_idx) {
        (Some(mi), Some(oi)) if mi == oi => {
            let Some(mut orm) = images.get(mi).and_then(convert_gltf_image_to_rgba8) else {
                return (None, false);
            };
            for px in orm.pixels.chunks_exact_mut(4) {
                px[0] = apply_occ_strength(px[0], occ_strength);
                px[3] = 255;
            }
            (Some(orm), true)
        }
        (Some(mi), Some(oi)) => {
            let mr = images.get(mi).and_then(convert_gltf_image_to_rgba8);
            let occ = images.get(oi).and_then(convert_gltf_image_to_rgba8);
            match (mr, occ) {
                (Some(mr_img), Some(occ_img)) => {
                    if mr_img.width == occ_img.width && mr_img.height == occ_img.height {
                        let mut pixels = Vec::with_capacity(mr_img.pixels.len());
                        for (m_px, o_px) in mr_img
                            .pixels
                            .chunks_exact(4)
                            .zip(occ_img.pixels.chunks_exact(4))
                        {
                            pixels.extend_from_slice(&[
                                apply_occ_strength(o_px[0], occ_strength),
                                m_px[1],
                                m_px[2],
                                255,
                            ]);
                        }
                        (
                            Some(RgbaImageData {
                                width: mr_img.width,
                                height: mr_img.height,
                                pixels,
                            }),
                            true,
                        )
                    } else {
                        let w = mr_img.width.max(occ_img.width);
                        let h = mr_img.height.max(occ_img.height);
                        let mut pixels = Vec::with_capacity((w as usize) * (h as usize) * 4);
                        for y in 0..h {
                            let v = (y as f32 + 0.5) / h as f32;
                            for x in 0..w {
                                let u = (x as f32 + 0.5) / w as f32;
                                let ao = apply_occ_strength(
                                    sample_channel_bilinear(&occ_img, u, v, 0),
                                    occ_strength,
                                );
                                let rough = sample_channel_bilinear(&mr_img, u, v, 1);
                                let metal = sample_channel_bilinear(&mr_img, u, v, 2);
                                pixels.extend_from_slice(&[ao, rough, metal, 255]);
                            }
                        }
                        (
                            Some(RgbaImageData {
                                width: w,
                                height: h,
                                pixels,
                            }),
                            true,
                        )
                    }
                }
                (Some(mut mr_img), None) => {
                    for px in mr_img.pixels.chunks_exact_mut(4) {
                        px[0] = 255;
                        px[3] = 255;
                    }
                    (Some(mr_img), false)
                }
                (None, Some(mut occ_img)) => {
                    for px in occ_img.pixels.chunks_exact_mut(4) {
                        px[0] = apply_occ_strength(px[0], occ_strength);
                        px[1] = 255;
                        px[2] = 255;
                        px[3] = 255;
                    }
                    (Some(occ_img), true)
                }
                (None, None) => (None, false),
            }
        }
        (Some(mi), None) => {
            let Some(mut mr_img) = images.get(mi).and_then(convert_gltf_image_to_rgba8) else {
                return (None, false);
            };
            // glTF 2.0: when occlusionTexture is absent, R channel of metallicRoughnessTexture is undefined -> set neutral 255
            for px in mr_img.pixels.chunks_exact_mut(4) {
                px[0] = 255;
                px[3] = 255;
            }
            (Some(mr_img), false)
        }
        (None, Some(oi)) => {
            let Some(mut occ_img) = images.get(oi).and_then(convert_gltf_image_to_rgba8) else {
                return (None, false);
            };
            for px in occ_img.pixels.chunks_exact_mut(4) {
                px[0] = apply_occ_strength(px[0], occ_strength);
                px[1] = 255;
                px[2] = 255;
                px[3] = 255;
            }
            (Some(occ_img), true)
        }
        (None, None) => (None, false),
    }
}
