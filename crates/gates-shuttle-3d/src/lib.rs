pub mod ibl;
pub mod jni_bridge;
pub mod model;
pub mod particles;
pub mod renderer;

use model::{ModelError, ShuttleModel};
use renderer::{RendererError, ShuttleRenderer};

pub use renderer::RenderParams;

#[derive(Debug)]
pub enum EngineError {
    Model(ModelError),
    Renderer(RendererError),
}

impl std::fmt::Display for EngineError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            EngineError::Model(e) => write!(f, "{e}"),
            EngineError::Renderer(e) => write!(f, "{e}"),
        }
    }
}

impl std::error::Error for EngineError {}

impl From<ModelError> for EngineError {
    fn from(value: ModelError) -> Self {
        EngineError::Model(value)
    }
}

impl From<RendererError> for EngineError {
    fn from(value: RendererError) -> Self {
        EngineError::Renderer(value)
    }
}

pub struct ShuttleEngine {
    renderer: ShuttleRenderer,
}

impl ShuttleEngine {
    pub fn from_glb_bytes(glb_bytes: &[u8], width: u32, height: u32) -> Result<Self, EngineError> {
        let model = ShuttleModel::from_glb_bytes(glb_bytes)?;
        let renderer = ShuttleRenderer::new(&model, width, height)?;
        Ok(Self { renderer })
    }

    pub fn width(&self) -> u32 {
        self.renderer.width()
    }

    pub fn height(&self) -> u32 {
        self.renderer.height()
    }

    pub fn sample_count(&self) -> u32 {
        self.renderer.sample_count()
    }

    pub fn adapter_name(&self) -> &str {
        self.renderer.adapter_name()
    }

    pub fn adapter_backend(&self) -> &str {
        self.renderer.adapter_backend()
    }

    pub fn resize(&mut self, width: u32, height: u32) -> Result<(), EngineError> {
        self.renderer.resize(width, height)?;
        Ok(())
    }

    pub fn render_argb(&mut self, params: RenderParams) -> Result<&[i32], EngineError> {
        Ok(self.renderer.render_argb(params)?)
    }

    pub fn render_rgba(&mut self, params: RenderParams) -> Result<Vec<u8>, EngineError> {
        Ok(self.renderer.render_rgba(params)?)
    }
}

/// Convenience helper for standalone Rust callers/tests: renders a single RGBA8 frame from GLB bytes.
pub fn render_to_rgba_vec(
    glb_bytes: &[u8],
    width: u32,
    height: u32,
    params: RenderParams,
) -> Result<Vec<u8>, EngineError> {
    let mut engine = ShuttleEngine::from_glb_bytes(glb_bytes, width, height)?;
    engine.render_rgba(params)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::model::ShuttleModel;
    use crate::particles::FireThrustSystem;
    use glam::Vec3;

    /// Builds a valid minimal binary glTF 2.0 (`.glb`) in memory containing a styled
    /// delta-shuttle pyramid mesh and named `NozzleEmitter_L` & `NozzleEmitter_R` nodes.
    fn build_synthetic_shuttle_glb(include_emitters: bool) -> Vec<u8> {
        // Shuttle-like diamond prism pointing along +Y (nose) with nozzles at -Y
        let positions: [[f32; 3]; 5] = [
            [0.0, 2.0, 0.0],   // 0: nose (+Y)
            [-1.2, -1.2, 0.0], // 1: left wingtip
            [1.2, -1.2, 0.0],  // 2: right wingtip
            [0.0, -1.0, 0.5],  // 3: dorsal spine (+Z)
            [0.0, -1.0, -0.4], // 4: belly (-Z)
        ];
        let indices: [u16; 18] = [
            0, 1, 3, // upper-left dorsal
            0, 3, 2, // upper-right dorsal
            0, 4, 1, // upper-left belly
            0, 2, 4, // upper-right belly
            1, 4, 3, // rear-left cap
            2, 3, 4, // rear-right cap
        ];

        let mut bin = Vec::new();
        for p in &positions {
            for c in p {
                bin.extend_from_slice(&c.to_le_bytes());
            }
        }
        let idx_offset = bin.len();
        for idx in &indices {
            bin.extend_from_slice(&idx.to_le_bytes());
        }
        let idx_byte_len = indices.len() * 2;
        while bin.len() % 4 != 0 {
            bin.push(0);
        }

        let nodes_json = if include_emitters {
            r#"[
                {"name": "ShuttleRoot", "translation": [0.0, 0.4, 0.0], "children": [1, 2, 3]},
                {"name": "HullMesh", "mesh": 0},
                {"name": "NozzleEmitter_L", "translation": [-0.32, -1.15, 0.0]},
                {"name": "NozzleEmitter_R", "translation": [0.32, -1.15, 0.0]}
            ]"#
        } else {
            r#"[{"name": "HullMesh", "mesh": 0}]"#
        };

        let json = format!(
            r#"{{
                "asset": {{"version": "2.0"}},
                "scene": 0,
                "scenes": [{{"nodes": [0]}}],
                "nodes": {nodes_json},
                "materials": [{{
                    "name": "CeramicTitanium",
                    "pbrMetallicRoughness": {{
                        "baseColorFactor": [0.85, 0.88, 0.92, 1.0],
                        "metallicFactor": 0.35,
                        "roughnessFactor": 0.32
                    }}
                }}],
                "meshes": [{{
                    "primitives": [{{
                        "attributes": {{"POSITION": 0}},
                        "indices": 1,
                        "material": 0
                    }}]
                }}],
                "accessors": [
                    {{
                        "bufferView": 0,
                        "componentType": 5126,
                        "count": 5,
                        "type": "VEC3",
                        "min": [-1.2, -1.2, -0.4],
                        "max": [1.2, 2.0, 0.5]
                    }},
                    {{
                        "bufferView": 1,
                        "componentType": 5123,
                        "count": 18,
                        "type": "SCALAR"
                    }}
                ],
                "bufferViews": [
                    {{"buffer": 0, "byteOffset": 0, "byteLength": 60}},
                    {{"buffer": 0, "byteOffset": {idx_offset}, "byteLength": {idx_byte_len}}}
                ],
                "buffers": [{{"byteLength": {}}}]
            }}"#,
            bin.len()
        );

        let mut json_bytes = json.into_bytes();
        while json_bytes.len() % 4 != 0 {
            json_bytes.push(b' ');
        }

        let total_len = 12 + 8 + json_bytes.len() + 8 + bin.len();
        let mut glb = Vec::with_capacity(total_len);
        glb.extend_from_slice(&0x4654_6C67_u32.to_le_bytes()); // "glTF"
        glb.extend_from_slice(&2_u32.to_le_bytes()); // version 2
        glb.extend_from_slice(&(total_len as u32).to_le_bytes());
        glb.extend_from_slice(&(json_bytes.len() as u32).to_le_bytes());
        glb.extend_from_slice(&0x4E4F_534A_u32.to_le_bytes()); // "JSON"
        glb.extend_from_slice(&json_bytes);
        glb.extend_from_slice(&(bin.len() as u32).to_le_bytes());
        glb.extend_from_slice(&0x004E_4942_u32.to_le_bytes()); // "BIN\0"
        glb.extend_from_slice(&bin);
        glb
    }

    #[test]
    fn glb_loader_normalizes_and_extracts_named_emitters() {
        let glb = build_synthetic_shuttle_glb(true);
        let model = ShuttleModel::from_glb_bytes(&glb).expect("valid synthetic GLB");

        // Flat face normals generated because POSITION-only GLB had no NORMAL attribute
        assert_eq!(model.indices.len(), 18);
        assert_eq!(model.vertices.len(), 18);

        // Verify normalized inside radius ~1.0 centered at origin
        let max_r = model
            .vertices
            .iter()
            .map(|v| Vec3::from_array(v.position).length())
            .fold(0.0_f32, f32::max);
        assert!(
            (max_r - 1.0).abs() < 1e-4,
            "expected max normalized radius ~1.0, got {max_r}"
        );

        // Verify named emitters were extracted symmetrically and point along -Y
        assert!(model.emitter_l.x < 0.0 && model.emitter_r.x > 0.0);
        assert!((model.emitter_l.x + model.emitter_r.x).abs() < 1e-4);
        assert!(model.emitter_l.y < -0.5);
        assert_eq!(model.exhaust_dir_l, Vec3::NEG_Y);
        assert_eq!(model.exhaust_dir_r, Vec3::NEG_Y);
    }

    #[test]
    fn glb_loader_falls_back_when_emitters_absent() {
        let glb = build_synthetic_shuttle_glb(false);
        let model = ShuttleModel::from_glb_bytes(&glb).expect("valid GLB without emitters");
        assert!(model.emitter_l.x < 0.0);
        assert!(model.emitter_r.x > 0.0);
        assert!((model.emitter_l.y - model.norm_bounds_min.y).abs() < 1e-5);
    }

    #[test]
    fn particle_pool_is_deterministic_and_clears_when_idle() {
        let mut sys = FireThrustSystem::new();
        let l = Vec3::new(-0.2, -0.8, 0.0);
        let r = Vec3::new(0.2, -0.8, 0.0);

        let idle = sys.update_and_build(l, Vec3::NEG_Y, r, Vec3::NEG_Y, 0.0, 0.0);
        assert!(idle.is_empty());

        for _ in 0..30 {
            let inst = sys.update_and_build(l, Vec3::NEG_Y, r, Vec3::NEG_Y, 1.0, 1.0 / 60.0);
            assert_eq!(inst.len(), 10);
        }
        assert_eq!(sys.active_particle_count(), 10);

        // Zero thrust + dt == 0 immediately clears
        let cleared = sys.update_and_build(l, Vec3::NEG_Y, r, Vec3::NEG_Y, 0.0, 0.0);
        assert!(cleared.is_empty());
        assert_eq!(sys.active_particle_count(), 0);
    }

    #[test]
    fn wgpu_offscreen_pbr_and_fire_thrust_render_end_to_end() {
        let glb = build_synthetic_shuttle_glb(true);
        let mut engine =
            ShuttleEngine::from_glb_bytes(&glb, 256, 256).expect("wgpu engine creation failed");

        eprintln!(
            "[gates-shuttle-3d test] GPU adapter: '{}' ({}), MSAA: {}x",
            engine.adapter_name(),
            engine.adapter_backend(),
            engine.sample_count()
        );

        // 1. Render idle hull (thrust = 0.0)
        let rgba_idle = engine
            .render_rgba(RenderParams {
                yaw_deg: 18.0,
                pitch_deg: -14.0,
                roll_deg: -6.0,
                thrust: 0.0,
                dt_sec: 0.0,
                zoom: 1.0,
            })
            .expect("idle render failed");
        assert_eq!(rgba_idle.len(), 256 * 256 * 4);

        // Corners must stay 100% transparent
        assert_eq!(rgba_idle[3], 0, "top-left corner should be transparent");
        let br_alpha = rgba_idle[(256 * 256 - 1) * 4 + 3];
        assert_eq!(br_alpha, 0, "bottom-right corner should be transparent");

        let opaque_idle = rgba_idle.chunks_exact(4).filter(|p| p[3] > 20).count();
        assert!(
            opaque_idle > 2000,
            "expected visible shuttle hull pixels, got {opaque_idle}"
        );

        // 2. Render active afterburner (thrust = 1.0) over several frames
        let mut rgba_fire = Vec::new();
        for _ in 0..10 {
            rgba_fire = engine
                .render_rgba(RenderParams {
                    yaw_deg: 18.0,
                    pitch_deg: -14.0,
                    roll_deg: -6.0,
                    thrust: 1.0,
                    dt_sec: 1.0 / 60.0,
                    zoom: 1.0,
                })
                .expect("fire render failed");
        }

        let visible_fire = rgba_fire.chunks_exact(4).filter(|p| p[3] > 10).count();
        assert!(
            visible_fire > opaque_idle,
            "expected FireThrust plume to expand lit pixel count ({visible_fire} vs idle {opaque_idle})"
        );

        // Verify warm orange/gold flame energy increased total red luminance significantly
        let red_sum_idle: u64 = rgba_idle.chunks_exact(4).map(|p| p[0] as u64).sum();
        let red_sum_fire: u64 = rgba_fire.chunks_exact(4).map(|p| p[0] as u64).sum();
        assert!(
            red_sum_fire > red_sum_idle,
            "expected afterburner FireThrust plume to increase red radiance ({red_sum_fire} vs {red_sum_idle})"
        );

        // 3. Verify resize + ARGB readback path (JNI fast path)
        engine.resize(192, 240).expect("resize failed");
        let argb = engine
            .render_argb(RenderParams {
                yaw_deg: -20.0,
                pitch_deg: 12.0,
                roll_deg: 8.0,
                thrust: 0.75,
                dt_sec: 1.0 / 60.0,
                zoom: 1.05,
            })
            .expect("argb render failed");
        assert_eq!(argb.len(), 192 * 240);
        let non_zero_argb = argb.iter().filter(|&&px| px != 0).count();
        assert!(non_zero_argb > 1000);
    }

    fn encode_solid_rgba_png(width: u32, height: u32, rgba: [u8; 4]) -> Vec<u8> {
        let mut buf = Vec::new();
        {
            let mut encoder = png::Encoder::new(&mut buf, width, height);
            encoder.set_color(png::ColorType::Rgba);
            encoder.set_depth(png::BitDepth::Eight);
            let mut writer = encoder.write_header().expect("png header");
            let mut pixels = Vec::with_capacity((width * height * 4) as usize);
            for _ in 0..(width * height) {
                pixels.extend_from_slice(&rgba);
            }
            writer.write_image_data(&pixels).expect("png data");
        }
        buf
    }

    /// Builds a valid glTF 2.0 `.glb` with embedded BaseColor, Tangent-Space Normal,
    /// and ORM (either packed or separate Occlusion + MetallicRoughness) PNG textures,
    /// plus explicit `NORMAL`, `TEXCOORD_0`, and MikkTSpace `TANGENT` attributes.
    fn build_textured_pbr_glb(
        base_rgba: [u8; 4],
        normal_rgba: [u8; 4],
        mr_rgba: [u8; 4],
        occ_rgba: Option<[u8; 4]>,
        handedness: f32,
    ) -> Vec<u8> {
        let positions: [[f32; 3]; 4] = [
            [-0.9, -0.9, 0.0],
            [0.9, -0.9, 0.0],
            [0.9, 0.9, 0.0],
            [-0.9, 0.9, 0.0],
        ];
        let normals: [[f32; 3]; 4] = [[0.0, 0.0, 1.0]; 4];
        let uvs: [[f32; 2]; 4] = [[0.0, 1.0], [1.0, 1.0], [1.0, 0.0], [0.0, 0.0]];
        let tangents: [[f32; 4]; 4] = [[1.0, 0.0, 0.0, handedness]; 4];
        let indices: [u16; 6] = [0, 1, 2, 0, 2, 3];

        let base_png = encode_solid_rgba_png(8, 8, base_rgba);
        let normal_png = encode_solid_rgba_png(8, 8, normal_rgba);
        let mr_png = encode_solid_rgba_png(8, 8, mr_rgba);
        let occ_png = occ_rgba.map(|c| encode_solid_rgba_png(4, 4, c));

        let mut bin = Vec::new();
        let push_aligned = |bin: &mut Vec<u8>, bytes: &[u8]| -> (usize, usize) {
            while bin.len() % 4 != 0 {
                bin.push(0);
            }
            let off = bin.len();
            bin.extend_from_slice(bytes);
            (off, bytes.len())
        };

        let mut raw = Vec::new();
        for p in &positions {
            for c in p {
                raw.extend_from_slice(&c.to_le_bytes());
            }
        }
        let (pos_off, pos_len) = push_aligned(&mut bin, &raw);

        raw.clear();
        for n in &normals {
            for c in n {
                raw.extend_from_slice(&c.to_le_bytes());
            }
        }
        let (norm_off, norm_len) = push_aligned(&mut bin, &raw);

        raw.clear();
        for uv in &uvs {
            for c in uv {
                raw.extend_from_slice(&c.to_le_bytes());
            }
        }
        let (uv_off, uv_len) = push_aligned(&mut bin, &raw);

        raw.clear();
        for t in &tangents {
            for c in t {
                raw.extend_from_slice(&c.to_le_bytes());
            }
        }
        let (tan_off, tan_len) = push_aligned(&mut bin, &raw);

        raw.clear();
        for idx in &indices {
            raw.extend_from_slice(&idx.to_le_bytes());
        }
        let (idx_off, idx_len) = push_aligned(&mut bin, &raw);

        let (base_off, base_len) = push_aligned(&mut bin, &base_png);
        let (nmap_off, nmap_len) = push_aligned(&mut bin, &normal_png);
        let (mr_off, mr_len) = push_aligned(&mut bin, &mr_png);

        let (occ_bv_json, occ_img_json, occ_tex_json, occ_mat_tex_idx) =
            if let Some(ref opng) = occ_png {
                let (o_off, o_len) = push_aligned(&mut bin, opng);
                (
                    format!(r#", {{"buffer": 0, "byteOffset": {o_off}, "byteLength": {o_len}}}"#),
                    r#", {"bufferView": 8, "mimeType": "image/png"}"#.to_string(),
                    r#", {"source": 3}"#.to_string(),
                    3,
                )
            } else {
                (String::new(), String::new(), String::new(), 2)
            };

        while bin.len() % 4 != 0 {
            bin.push(0);
        }

        let json = format!(
            r#"{{
                "asset": {{"version": "2.0"}},
                "scene": 0,
                "scenes": [{{"nodes": [0]}}],
                "nodes": [{{"name": "BakedHull", "mesh": 0}}],
                "images": [
                    {{"bufferView": 5, "mimeType": "image/png"}},
                    {{"bufferView": 6, "mimeType": "image/png"}},
                    {{"bufferView": 7, "mimeType": "image/png"}}{occ_img_json}
                ],
                "textures": [
                    {{"source": 0}},
                    {{"source": 1}},
                    {{"source": 2}}{occ_tex_json}
                ],
                "materials": [{{
                    "name": "BakedShuttlePBR",
                    "pbrMetallicRoughness": {{
                        "baseColorFactor": [1.0, 1.0, 1.0, 1.0],
                        "baseColorTexture": {{"index": 0}},
                        "metallicFactor": 1.0,
                        "roughnessFactor": 1.0,
                        "metallicRoughnessTexture": {{"index": 2}}
                    }},
                    "normalTexture": {{"index": 1, "scale": 1.0}},
                    "occlusionTexture": {{"index": {occ_mat_tex_idx}, "strength": 1.0}}
                }}],
                "meshes": [{{
                    "primitives": [{{
                        "attributes": {{
                            "POSITION": 0,
                            "NORMAL": 1,
                            "TEXCOORD_0": 2,
                            "TANGENT": 3
                        }},
                        "indices": 4,
                        "material": 0
                    }}]
                }}],
                "accessors": [
                    {{"bufferView": 0, "componentType": 5126, "count": 4, "type": "VEC3", "min": [-0.9, -0.9, 0.0], "max": [0.9, 0.9, 0.0]}},
                    {{"bufferView": 1, "componentType": 5126, "count": 4, "type": "VEC3"}},
                    {{"bufferView": 2, "componentType": 5126, "count": 4, "type": "VEC2"}},
                    {{"bufferView": 3, "componentType": 5126, "count": 4, "type": "VEC4"}},
                    {{"bufferView": 4, "componentType": 5123, "count": 6, "type": "SCALAR"}}
                ],
                "bufferViews": [
                    {{"buffer": 0, "byteOffset": {pos_off}, "byteLength": {pos_len}}},
                    {{"buffer": 0, "byteOffset": {norm_off}, "byteLength": {norm_len}}},
                    {{"buffer": 0, "byteOffset": {uv_off}, "byteLength": {uv_len}}},
                    {{"buffer": 0, "byteOffset": {tan_off}, "byteLength": {tan_len}}},
                    {{"buffer": 0, "byteOffset": {idx_off}, "byteLength": {idx_len}}},
                    {{"buffer": 0, "byteOffset": {base_off}, "byteLength": {base_len}}},
                    {{"buffer": 0, "byteOffset": {nmap_off}, "byteLength": {nmap_len}}},
                    {{"buffer": 0, "byteOffset": {mr_off}, "byteLength": {mr_len}}}{occ_bv_json}
                ],
                "buffers": [{{"byteLength": {}}}]
            }}"#,
            bin.len()
        );

        let mut json_bytes = json.into_bytes();
        while json_bytes.len() % 4 != 0 {
            json_bytes.push(b' ');
        }

        let total_len = 12 + 8 + json_bytes.len() + 8 + bin.len();
        let mut glb = Vec::with_capacity(total_len);
        glb.extend_from_slice(&0x4654_6C67_u32.to_le_bytes());
        glb.extend_from_slice(&2_u32.to_le_bytes());
        glb.extend_from_slice(&(total_len as u32).to_le_bytes());
        glb.extend_from_slice(&(json_bytes.len() as u32).to_le_bytes());
        glb.extend_from_slice(&0x4E4F_534A_u32.to_le_bytes());
        glb.extend_from_slice(&json_bytes);
        glb.extend_from_slice(&(bin.len() as u32).to_le_bytes());
        glb.extend_from_slice(&0x004E_4942_u32.to_le_bytes());
        glb.extend_from_slice(&bin);
        glb
    }

    #[test]
    fn glb_loader_extracts_baked_pbr_textures_tangents_and_merges_separate_orm() {
        // Test separate Occlusion (4x4, R=90) + MetallicRoughness (8x8, G=120, B=200) merge + handedness -1.0
        let glb = build_textured_pbr_glb(
            [240, 40, 40, 255],
            [128, 160, 240, 255],
            [0, 120, 200, 255],
            Some([90, 90, 90, 255]),
            -1.0,
        );
        let model = ShuttleModel::from_glb_bytes(&glb).expect("textured GLB parse failed");

        assert!(model.has_base_color_tex);
        assert!(model.has_normal_tex);
        assert!(model.has_orm_tex);
        assert!(model.has_ao_tex);

        let orm = model.orm_tex.as_ref().expect("merged ORM expected");
        assert_eq!((orm.width, orm.height), (8, 8));
        // Merged RGBA: R=90 (from separate occ), G=120 (roughness), B=200 (metallic), A=255
        assert_eq!(&orm.pixels[0..4], &[90, 120, 200, 255]);

        // Verify UV and MikkTSpace tangent + handedness (-1.0) preserved
        assert_eq!(model.vertices.len(), 4);
        assert!((model.vertices[1].uv[0] - 1.0).abs() < 1e-5);
        assert!((model.vertices[0].tangent[0] - 1.0).abs() < 1e-5);
        assert!((model.vertices[0].tangent[3] + 1.0).abs() < 1e-5);
    }

    #[test]
    fn wgpu_renders_baked_base_color_normal_and_cycles_ao_textures() {
        // Render red baseColor + bright AO (255) vs green baseColor + dark AO (40)
        let glb_red_bright = build_textured_pbr_glb(
            [235, 30, 30, 255],
            [128, 128, 255, 255],
            [255, 110, 20, 255],
            None,
            1.0,
        );
        let glb_red_dark_ao = build_textured_pbr_glb(
            [235, 30, 30, 255],
            [128, 128, 255, 255],
            [40, 110, 20, 255],
            None,
            1.0,
        );

        let rgba_bright = render_to_rgba_vec(&glb_red_bright, 128, 128, RenderParams::default())
            .expect("bright baked PBR render failed");
        let rgba_dark = render_to_rgba_vec(&glb_red_dark_ao, 128, 128, RenderParams::default())
            .expect("dark AO baked PBR render failed");

        let red_bright: u64 = rgba_bright.chunks_exact(4).map(|p| p[0] as u64).sum();
        let green_bright: u64 = rgba_bright.chunks_exact(4).map(|p| p[1] as u64).sum();
        let red_dark: u64 = rgba_dark.chunks_exact(4).map(|p| p[0] as u64).sum();

        assert!(
            red_bright > green_bright * 2,
            "expected red baseColorTexture to dominate green channel (R={red_bright}, G={green_bright})"
        );
        assert!(
            red_bright > red_dark,
            "expected real Cycles AO (ORM.r=255 vs 40) to darken shaded diffuse/IBL (bright={red_bright}, dark={red_dark})"
        );
    }
}
