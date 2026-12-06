use std::f32::consts::PI;
use std::sync::OnceLock;

use glam::Vec3;

pub const PMREM_BASE_SIZE: u32 = 64;
pub const PMREM_MIP_COUNT: u32 = 6; // 64 -> 32 -> 16 -> 8 -> 4 -> 2
pub const IRRADIANCE_SIZE: u32 = 16;
pub const DFG_LUT_SIZE: u32 = 64;

const PMREM_SAMPLE_COUNTS: [u32; PMREM_MIP_COUNT as usize] = [16, 32, 48, 64, 64, 64];
const IRRADIANCE_SAMPLE_COUNT: u32 = 64;
const DFG_SAMPLE_COUNT: u32 = 64;

static CACHED_STUDIO_IBL: OnceLock<StudioIblData> = OnceLock::new();

/// Deterministic IEEE-754 binary32 (`f32`) to binary16 (`f16` bits in `u16`) encoder.
/// Maps NaN to `0.0` and clamps overflow/Inf to max finite f16 (`±65504.0`) so GPU
/// IBL textures never contain non-finite texels.
#[inline]
pub fn f32_to_f16(value: f32) -> u16 {
    let bits = value.to_bits();
    let sign = ((bits >> 16) & 0x8000) as u16;
    let exp_bits = ((bits >> 23) & 0xFF) as i32;
    let mant = bits & 0x007F_FFFF;

    // NaN -> +0.0
    if exp_bits == 0xFF && mant != 0 {
        return 0;
    }

    let exp = exp_bits - 127;

    // Overflow or Infinity -> clamp to max finite half-float (65504.0 = 0x7BFF)
    if exp > 15 {
        return sign | 0x7BFF;
    }

    // Normal binary16 range
    if exp >= -14 {
        let mut h_exp = (exp + 15) as u32;
        // Round to nearest even
        let lsb = (mant >> 13) & 1;
        let round_bias = 0x0000_0FFF + lsb;
        let rounded = mant + round_bias;
        let mut h_mant = rounded >> 13;
        if h_mant == 0x400 {
            h_mant = 0;
            h_exp += 1;
            if h_exp >= 31 {
                return sign | 0x7BFF;
            }
        }
        return sign | ((h_exp as u16) << 10) | (h_mant as u16);
    }

    // Subnormal binary16 range
    if exp >= -24 {
        let shift = (-14 - exp) as u32;
        let full_mant = 0x0080_0000 | mant;
        let total_shift = shift + 13;
        let lsb = (full_mant >> total_shift) & 1;
        let round_bias = (1u32 << (total_shift - 1)) - 1 + lsb;
        let h_mant = (full_mant + round_bias) >> total_shift;
        return sign | (h_mant as u16);
    }

    // Underflow to signed zero
    sign
}

#[inline(always)]
fn smoothstep(edge0: f32, edge1: f32, x: f32) -> f32 {
    let t = (x - edge0) / (edge1 - edge0);
    let t = if t < 0.0 {
        0.0
    } else if t > 1.0 {
        1.0
    } else {
        t
    };
    t * t * (3.0 - 2.0 * t)
}

#[inline(always)]
fn radical_inverse_vdc(mut bits: u32) -> f32 {
    bits = bits.rotate_right(16);
    bits = ((bits & 0x5555_5555) << 1) | ((bits & 0xAAAA_AAAA) >> 1);
    bits = ((bits & 0x3333_3333) << 2) | ((bits & 0xCCCC_CCCC) >> 2);
    bits = ((bits & 0x0F0F_0F0F) << 4) | ((bits & 0xF0F0_F0F0) >> 4);
    bits = ((bits & 0x00FF_00FF) << 8) | ((bits & 0xFF00_FF00) >> 8);
    (bits as f32) * 2.328_306_4e-10
}

#[inline(always)]
fn hammersley(i: u32, n: u32) -> (f32, f32) {
    ((i as f32 + 0.5) / (n as f32), radical_inverse_vdc(i))
}

#[inline(always)]
fn build_orthonormal_basis_raw(nx: f32, ny: f32, nz: f32) -> ([f32; 3], [f32; 3]) {
    // Tangent = normalize(up x N), Bitangent = N x Tangent
    let (tx, ty, tz) = if nz.abs() < 0.999 {
        // up = (0, 0, 1) -> up x n = (-ny, nx, 0)
        let inv_len = 1.0 / (nx * nx + ny * ny).sqrt();
        (-ny * inv_len, nx * inv_len, 0.0)
    } else {
        // up = (1, 0, 0) -> up x n = (0, -nz, ny)
        let inv_len = 1.0 / (ny * ny + nz * nz).sqrt();
        (0.0, -nz * inv_len, ny * inv_len)
    };
    let bx = ny * tz - nz * ty;
    let by = nz * tx - nx * tz;
    let bz = nx * ty - ny * tx;
    ([tx, ty, tz], [bx, by, bz])
}

/// Maps a WebGPU/Vulkan cubemap face (`0..6`: `+X, -X, +Y, -Y, +Z, -Z`) and
/// normalized texel coordinates `(u, v)` in `[-1, 1]` (where `u` goes left->right
/// and `v` goes top->bottom) to a unit 3D world direction.
#[inline(always)]
pub fn cubemap_face_dir(face: u32, u: f32, v: f32) -> Vec3 {
    let [x, y, z] = cubemap_face_dir_raw(face, u, v);
    Vec3::new(x, y, z)
}

#[inline(always)]
fn cubemap_face_dir_raw(face: u32, u: f32, v: f32) -> [f32; 3] {
    let (x, y, z) = match face {
        0 => (1.0, -v, -u),  // +X
        1 => (-1.0, -v, u),  // -X
        2 => (u, 1.0, v),    // +Y
        3 => (u, -1.0, -v),  // -Y
        4 => (u, -v, 1.0),   // +Z
        _ => (-u, -v, -1.0), // -Z
    };
    let inv_len = 1.0 / (x * x + y * y + z * z).sqrt();
    [x * inv_len, y * inv_len, z * inv_len]
}

/// Fast unit-vector evaluator for the neutral-white / silver aerospace automotive Studio Cyclorama
/// HDR environment (ZERO blue space tint, ZERO transcendental trig calls):
/// - Neutral dark charcoal floor (`0.035`)
/// - Smooth neutral silver studio wrap dome (`0.14..0.28`)
/// - 4 crisp HDR photographic studio softboxes:
///   1. Hero Upper-Left Longitudinal Strip Softbox (`[4.2, 4.12, 4.00]`)
///   2. Right-Side Grazing Aerospace Edge Strip Softbox (`[2.6, 2.6, 2.65]`)
///   3. Overhead / Top-Rear Neutral-White Rim Softbox (`[3.4, 3.4, 3.4]`)
///   4. Soft Front-Top Fill Softbox (`[0.55, 0.55, 0.56]`)
#[inline(always)]
fn eval_studio_hdr_unit(dx: f32, dy: f32, dz: f32) -> [f32; 3] {
    // High-Dynamic-Range Dark Automotive Studio Cyclorama (contrast ~75:1, ZERO blue tint!):
    // Dark velvet studio walls (0.045..0.105) let sculpted nacelle valleys stay rich & dimensional,
    // while crisp HDR linear softbox strips (3.2..6.8) paint razor-sharp metallic & satin reflections!
    let floor_to_dome = smoothstep(-0.55, 0.05, dy * 0.35 + dz * 0.65);
    let dome_elev = smoothstep(-0.15, 0.85, dz * 0.70 + dy * 0.30);
    let ax = dx.abs();
    let side_wrap = 1.0 - ax * ax * (1.5 - 0.5 * ax);
    let dome_luma = (0.045 + 0.060 * dome_elev) * (0.82 + 0.18 * side_wrap);
    let base_luma = 0.016 + (dome_luma - 0.016) * floor_to_dome;

    let mut r = base_luma;
    let mut g = base_luma;
    let mut b = base_luma;

    // 1. Hero Left Raking Automotive Strip Softbox (warm-neutral [6.8, 6.72, 6.60], low grazing elevation!)
    if dz > 0.16 && (dx + 0.62).abs() < 0.22 && (dy - 0.04).abs() < 0.72 {
        let s1 = (1.0 - smoothstep(0.11, 0.22, (dx + 0.62).abs()))
            * (1.0 - smoothstep(0.56, 0.72, (dy - 0.04).abs()))
            * smoothstep(0.16, 0.38, dz)
            * (1.0 - smoothstep(0.68, 0.86, dz));
        r += 6.80 * s1;
        g += 6.72 * s1;
        b += 6.60 * s1;
    }

    // 2. Right Grazing Metallic Edge Strip Softbox (crisp neutral [4.6, 4.6, 4.66])
    if dx > 0.58 && (dy + 0.04).abs() < 0.68 && (dz - 0.24).abs() < 0.34 {
        let s2 = smoothstep(0.58, 0.74, dx)
            * (1.0 - smoothstep(0.52, 0.68, (dy + 0.04).abs()))
            * (1.0 - smoothstep(0.20, 0.34, (dz - 0.24).abs()));
        r += 4.60 * s2;
        g += 4.60 * s2;
        b += 4.66 * s2;
    }

    // 3. Aft-Overhead Engine & Spine Key Strip Softbox ([5.4, 5.36, 5.30] -> gleams across smoked-titanium nozzles!)
    if dy < -0.44 && ax < 0.62 && (dz - 0.44).abs() < 0.40 {
        let s3 = (1.0 - smoothstep(0.46, 0.62, ax))
            * smoothstep(-0.44, -0.62, dy)
            * (1.0 - smoothstep(0.24, 0.40, (dz - 0.44).abs()));
        r += 5.40 * s3;
        g += 5.36 * s3;
        b += 5.30 * s3;
    }

    // 4. Nose-Top Rim Strip Softbox ([3.4, 3.4, 3.44] -> cleanly carves black carbon nose & leading edges!)
    if dy > 0.54 && ax < 0.56 && (dz - 0.26).abs() < 0.42 {
        let s4 = (1.0 - smoothstep(0.40, 0.56, ax))
            * smoothstep(0.54, 0.70, dy)
            * (1.0 - smoothstep(0.26, 0.42, (dz - 0.26).abs()));
        r += 3.40 * s4;
        g += 3.40 * s4;
        b += 3.44 * s4;
    }

    [r, g, b]
}

/// Evaluates the neutral-white / silver aerospace automotive Studio Cyclorama HDR environment
/// for an arbitrary direction vector (ZERO blue space tint).
#[inline]
pub fn eval_studio_hdr(dir: Vec3) -> Vec3 {
    let d = dir.normalize_or(Vec3::Z);
    let [r, g, b] = eval_studio_hdr_unit(d.x, d.y, d.z);
    Vec3::new(r, g, b)
}

/// CPU-generated Studio IBL data ready for GPU upload or verification tests.
pub struct StudioIblData {
    /// 6 mip levels (`64 -> 32 -> 16 -> 8 -> 4 -> 2`), each storing `6 * size * size` linear RGBA texels.
    pub prefiltered_mips: Vec<Vec<[f32; 4]>>,
    /// Diffuse irradiance cubemap (`16x16` per face, 6 faces), storing normalized `E(n) / PI` linear RGBA texels.
    pub irradiance_faces: Vec<[f32; 4]>,
    /// Split-Sum Karis DFG BRDF LUT (`64x64`, `u = NdotV`, `v = roughness`), R = scale, G = bias.
    pub dfg_lut: Vec<[f32; 4]>,
}

impl StudioIblData {
    pub fn generate() -> Self {
        let prefiltered_mips = generate_pmrem_cubemap();
        let irradiance_faces = generate_irradiance_cubemap();
        let dfg_lut = generate_dfg_lut();
        Self {
            prefiltered_mips,
            irradiance_faces,
            dfg_lut,
        }
    }

    /// Returns a process-wide cached instance so repeated renderer initializations avoid re-baking.
    pub fn cached() -> &'static Self {
        CACHED_STUDIO_IBL.get_or_init(Self::generate)
    }
}

fn precompute_ggx_tangent_half_vectors(sample_count: u32, roughness: f32) -> Vec<[f32; 3]> {
    // At mip 0 (roughness = 0.0), use a tiny effective roughness so 16 Hammersley samples
    // provide crisp sub-texel anti-aliasing around the exact reflection direction.
    let r = roughness.max(0.025);
    let a = r * r;
    let a2 = a * a;

    let mut out = Vec::with_capacity(sample_count as usize);
    for i in 0..sample_count {
        let (xi_0, xi_1) = hammersley(i, sample_count);
        let phi = 2.0 * PI * xi_0;
        let cos_theta = ((1.0 - xi_1) / (1.0 + (a2 - 1.0) * xi_1)).max(0.0).sqrt();
        let sin_theta = (1.0 - cos_theta * cos_theta).max(0.0).sqrt();
        out.push([phi.cos() * sin_theta, phi.sin() * sin_theta, cos_theta]);
    }
    out
}

fn generate_pmrem_cubemap() -> Vec<Vec<[f32; 4]>> {
    let mut mips = Vec::with_capacity(PMREM_MIP_COUNT as usize);

    for mip in 0..PMREM_MIP_COUNT {
        let size = (PMREM_BASE_SIZE >> mip).max(1);
        let roughness = (mip as f32) / ((PMREM_MIP_COUNT - 1) as f32);
        let sample_count = PMREM_SAMPLE_COUNTS[mip as usize];
        let half_vectors = precompute_ggx_tangent_half_vectors(sample_count, roughness);

        let inv_size = 1.0 / (size as f32);
        let face_texels = (size * size) as usize;
        let mut mip_data = vec![[0.0f32; 4]; 6 * face_texels];

        for face in 0..6u32 {
            let face_offset = (face as usize) * face_texels;
            for y in 0..size {
                let v = ((y as f32) + 0.5) * inv_size * 2.0 - 1.0;
                let row_offset = face_offset + (y * size) as usize;
                for x in 0..size {
                    let u = ((x as f32) + 0.5) * inv_size * 2.0 - 1.0;
                    let [nx, ny, nz] = cubemap_face_dir_raw(face, u, v);
                    let ([tx, ty, tz], [bx, by, bz]) = build_orthonormal_basis_raw(nx, ny, nz);

                    let mut acc_r = 0.0f32;
                    let mut acc_g = 0.0f32;
                    let mut acc_b = 0.0f32;
                    let mut total_weight = 0.0f32;

                    // Split-sum isotropic assumption: V = R = N.
                    // Because (T, B, N) is orthonormal and h_tan is unit length, H and L are unit length.
                    for &[htx, hty, htz] in &half_vectors {
                        let hx = tx * htx + bx * hty + nx * htz;
                        let hy = ty * htx + by * hty + ny * htz;
                        let hz = tz * htx + bz * hty + nz * htz;
                        let two_ndoth = 2.0 * htz;
                        let lx = two_ndoth * hx - nx;
                        let ly = two_ndoth * hy - ny;
                        let lz = two_ndoth * hz - nz;
                        let n_dot_l = 2.0 * htz * htz - 1.0;
                        if n_dot_l > 0.0 {
                            let [er, eg, eb] = eval_studio_hdr_unit(lx, ly, lz);
                            acc_r += er * n_dot_l;
                            acc_g += eg * n_dot_l;
                            acc_b += eb * n_dot_l;
                            total_weight += n_dot_l;
                        }
                    }

                    let px = if total_weight > 1e-6 {
                        let inv_w = 1.0 / total_weight;
                        [acc_r * inv_w, acc_g * inv_w, acc_b * inv_w, 1.0]
                    } else {
                        let [er, eg, eb] = eval_studio_hdr_unit(nx, ny, nz);
                        [er, eg, eb, 1.0]
                    };

                    mip_data[row_offset + x as usize] = px;
                }
            }
        }

        mips.push(mip_data);
    }

    mips
}

fn generate_irradiance_cubemap() -> Vec<[f32; 4]> {
    // Cosine-weighted hemisphere importance sampling (Malley's method).
    // With PDF = cos(theta) / PI, the estimator for normalized diffuse irradiance
    // E(n) / PI = (1 / PI) * integral L(l) (n·l) d_omega is simply (1 / N) * sum L(l_i).
    let mut cos_samples = Vec::with_capacity(IRRADIANCE_SAMPLE_COUNT as usize);
    for i in 0..IRRADIANCE_SAMPLE_COUNT {
        let (xi_0, xi_1) = hammersley(i, IRRADIANCE_SAMPLE_COUNT);
        let phi = 2.0 * PI * xi_0;
        let r = xi_1.sqrt();
        let z = (1.0 - xi_1).max(0.0).sqrt();
        cos_samples.push([phi.cos() * r, phi.sin() * r, z]);
    }

    let size = IRRADIANCE_SIZE;
    let inv_size = 1.0 / (size as f32);
    let inv_samples = 1.0 / (IRRADIANCE_SAMPLE_COUNT as f32);
    let face_texels = (size * size) as usize;
    let mut out = vec![[0.0f32; 4]; 6 * face_texels];

    for face in 0..6u32 {
        let face_offset = (face as usize) * face_texels;
        for y in 0..size {
            let v = ((y as f32) + 0.5) * inv_size * 2.0 - 1.0;
            let row_offset = face_offset + (y * size) as usize;
            for x in 0..size {
                let u = ((x as f32) + 0.5) * inv_size * 2.0 - 1.0;
                let [nx, ny, nz] = cubemap_face_dir_raw(face, u, v);
                let ([tx, ty, tz], [bx, by, bz]) = build_orthonormal_basis_raw(nx, ny, nz);

                let mut acc_r = 0.0f32;
                let mut acc_g = 0.0f32;
                let mut acc_b = 0.0f32;
                for &[sx, sy, sz] in &cos_samples {
                    let lx = tx * sx + bx * sy + nx * sz;
                    let ly = ty * sx + by * sy + ny * sz;
                    let lz = tz * sx + bz * sy + nz * sz;
                    let [er, eg, eb] = eval_studio_hdr_unit(lx, ly, lz);
                    acc_r += er;
                    acc_g += eg;
                    acc_b += eb;
                }
                out[row_offset + x as usize] = [
                    acc_r * inv_samples,
                    acc_g * inv_samples,
                    acc_b * inv_samples,
                    1.0,
                ];
            }
        }
    }

    out
}

#[inline(always)]
fn geometry_schlick_ggx_ibl(n_dot_x: f32, k: f32) -> f32 {
    let denom = n_dot_x * (1.0 - k) + k;
    n_dot_x / if denom > 1e-6 { denom } else { 1e-6 }
}

fn integrate_brdf(n_dot_v: f32, roughness: f32, half_vectors: &[[f32; 3]]) -> (f32, f32) {
    let vx = (1.0 - n_dot_v * n_dot_v).max(0.0).sqrt();
    let vz = n_dot_v;
    let a = roughness * roughness;
    let k = a * 0.5;
    let g_v = geometry_schlick_ggx_ibl(n_dot_v, k);

    let mut scale = 0.0f32;
    let mut bias = 0.0f32;

    for &[hx, _hy, hz] in half_vectors {
        let v_dot_h = (vx * hx + vz * hz).max(0.0);
        let n_dot_l = 2.0 * v_dot_h * hz - vz;

        if n_dot_l > 0.0 {
            let g = g_v * geometry_schlick_ggx_ibl(n_dot_l, k);
            let denom = hz * n_dot_v;
            let g_vis = (g * v_dot_h) / if denom > 1e-6 { denom } else { 1e-6 };
            let one_minus = (1.0 - v_dot_h).clamp(0.0, 1.0);
            let om2 = one_minus * one_minus;
            let fc = om2 * om2 * one_minus;

            scale += (1.0 - fc) * g_vis;
            bias += fc * g_vis;
        }
    }

    let inv_n = 1.0 / (half_vectors.len() as f32);
    ((scale * inv_n).clamp(0.0, 1.0), (bias * inv_n).clamp(0.0, 1.0))
}

fn generate_dfg_lut() -> Vec<[f32; 4]> {
    let size = DFG_LUT_SIZE;
    let inv_size = 1.0 / (size as f32);
    let mut out = vec![[0.0f32; 4]; (size * size) as usize];

    for y in 0..size {
        let roughness = (((y as f32) + 0.5) * inv_size).clamp(0.02, 1.0);
        let a = roughness * roughness;
        let a2 = a * a;

        // Precompute GGX tangent half-vectors once per roughness row
        let mut half_vectors = Vec::with_capacity(DFG_SAMPLE_COUNT as usize);
        for i in 0..DFG_SAMPLE_COUNT {
            let (xi_0, xi_1) = hammersley(i, DFG_SAMPLE_COUNT);
            let phi = 2.0 * PI * xi_0;
            let cos_theta = ((1.0 - xi_1) / (1.0 + (a2 - 1.0) * xi_1)).max(0.0).sqrt();
            let sin_theta = (1.0 - cos_theta * cos_theta).max(0.0).sqrt();
            half_vectors.push([phi.cos() * sin_theta, phi.sin() * sin_theta, cos_theta]);
        }

        let row_offset = (y * size) as usize;
        for x in 0..size {
            let n_dot_v = (((x as f32) + 0.5) * inv_size).clamp(0.001, 1.0);
            let (scale, bias) = integrate_brdf(n_dot_v, roughness, &half_vectors);
            out[row_offset + x as usize] = [scale, bias, 0.0, 1.0];
        }
    }

    out
}

fn pack_rgba16f(texels: &[[f32; 4]]) -> Vec<u8> {
    let mut bytes = Vec::with_capacity(texels.len() * 8);
    for px in texels {
        for &c in px {
            bytes.extend_from_slice(&f32_to_f16(c).to_le_bytes());
        }
    }
    bytes
}

fn pack_rgba8_clamped(texels: &[[f32; 4]]) -> Vec<u8> {
    let mut bytes = Vec::with_capacity(texels.len() * 4);
    for px in texels {
        for &c in px {
            let clamped = if c.is_finite() {
                c.clamp(0.0, 1.0)
            } else {
                0.0
            };
            bytes.push((clamped * 255.0 + 0.5) as u8);
        }
    }
    bytes
}

/// GPU-resident Studio IBL resources bound at `@group(2)`:
/// - `binding(0)`: Prefiltered specular Studio IBL cubemap (PMREM, 6 mips)
/// - `binding(1)`: Diffuse irradiance cubemap (16x16 per face)
/// - `binding(2)`: Split-Sum Karis DFG BRDF LUT (64x64)
/// - `binding(3)`: Linear `ClampToEdge` filtering sampler
pub struct StudioIblGpu {
    bind_group_layout: wgpu::BindGroupLayout,
    bind_group: wgpu::BindGroup,
}

impl StudioIblGpu {
    /// Creates GPU Studio IBL textures using `Rgba16Float` (standard WebGPU/Vulkan/DX12/Metal).
    pub fn new(device: &wgpu::Device, queue: &wgpu::Queue) -> Self {
        Self::new_with_format(device, queue, wgpu::TextureFormat::Rgba16Float)
    }

    /// Checks adapter `Rgba16Float` filterability and gracefully falls back to `Rgba8Unorm`
    /// only if a constrained adapter lacks `FILTERABLE` support for `Rgba16Float`.
    pub fn new_for_adapter(
        adapter: &wgpu::Adapter,
        device: &wgpu::Device,
        queue: &wgpu::Queue,
    ) -> Self {
        let f16_filterable = adapter
            .get_texture_format_features(wgpu::TextureFormat::Rgba16Float)
            .flags
            .contains(wgpu::TextureFormatFeatureFlags::FILTERABLE);
        let format = if f16_filterable {
            wgpu::TextureFormat::Rgba16Float
        } else {
            wgpu::TextureFormat::Rgba8Unorm
        };
        Self::new_with_format(device, queue, format)
    }

    fn new_with_format(
        device: &wgpu::Device,
        queue: &wgpu::Queue,
        format: wgpu::TextureFormat,
    ) -> Self {
        let data = StudioIblData::cached();
        let is_f16 = format == wgpu::TextureFormat::Rgba16Float;
        let bytes_per_pixel: u32 = if is_f16 { 8 } else { 4 };

        // 1. Prefiltered Specular Studio IBL Cubemap (PMREM: 64x64x6, 6 mips)
        let prefiltered_tex = device.create_texture(&wgpu::TextureDescriptor {
            label: Some("studio_ibl_prefiltered_cube"),
            size: wgpu::Extent3d {
                width: PMREM_BASE_SIZE,
                height: PMREM_BASE_SIZE,
                depth_or_array_layers: 6,
            },
            mip_level_count: PMREM_MIP_COUNT,
            sample_count: 1,
            dimension: wgpu::TextureDimension::D2,
            format,
            usage: wgpu::TextureUsages::TEXTURE_BINDING | wgpu::TextureUsages::COPY_DST,
            view_formats: &[],
        });

        for (mip_idx, mip_texels) in data.prefiltered_mips.iter().enumerate() {
            let mip_size = (PMREM_BASE_SIZE >> mip_idx).max(1);
            let payload = if is_f16 {
                pack_rgba16f(mip_texels)
            } else {
                pack_rgba8_clamped(mip_texels)
            };
            queue.write_texture(
                wgpu::TexelCopyTextureInfo {
                    texture: &prefiltered_tex,
                    mip_level: mip_idx as u32,
                    origin: wgpu::Origin3d::ZERO,
                    aspect: wgpu::TextureAspect::All,
                },
                &payload,
                wgpu::TexelCopyBufferLayout {
                    offset: 0,
                    bytes_per_row: Some(mip_size * bytes_per_pixel),
                    rows_per_image: Some(mip_size),
                },
                wgpu::Extent3d {
                    width: mip_size,
                    height: mip_size,
                    depth_or_array_layers: 6,
                },
            );
        }

        let prefiltered_view = prefiltered_tex.create_view(&wgpu::TextureViewDescriptor {
            label: Some("studio_ibl_prefiltered_cube_view"),
            dimension: Some(wgpu::TextureViewDimension::Cube),
            ..Default::default()
        });

        // 2. Diffuse Irradiance Cubemap (16x16x6, 1 mip)
        let irradiance_tex = device.create_texture(&wgpu::TextureDescriptor {
            label: Some("studio_ibl_irradiance_cube"),
            size: wgpu::Extent3d {
                width: IRRADIANCE_SIZE,
                height: IRRADIANCE_SIZE,
                depth_or_array_layers: 6,
            },
            mip_level_count: 1,
            sample_count: 1,
            dimension: wgpu::TextureDimension::D2,
            format,
            usage: wgpu::TextureUsages::TEXTURE_BINDING | wgpu::TextureUsages::COPY_DST,
            view_formats: &[],
        });

        let irradiance_payload = if is_f16 {
            pack_rgba16f(&data.irradiance_faces)
        } else {
            pack_rgba8_clamped(&data.irradiance_faces)
        };
        queue.write_texture(
            wgpu::TexelCopyTextureInfo {
                texture: &irradiance_tex,
                mip_level: 0,
                origin: wgpu::Origin3d::ZERO,
                aspect: wgpu::TextureAspect::All,
            },
            &irradiance_payload,
            wgpu::TexelCopyBufferLayout {
                offset: 0,
                bytes_per_row: Some(IRRADIANCE_SIZE * bytes_per_pixel),
                rows_per_image: Some(IRRADIANCE_SIZE),
            },
            wgpu::Extent3d {
                width: IRRADIANCE_SIZE,
                height: IRRADIANCE_SIZE,
                depth_or_array_layers: 6,
            },
        );

        let irradiance_view = irradiance_tex.create_view(&wgpu::TextureViewDescriptor {
            label: Some("studio_ibl_irradiance_cube_view"),
            dimension: Some(wgpu::TextureViewDimension::Cube),
            ..Default::default()
        });

        // 3. Split-Sum Karis DFG BRDF LUT (64x64 2D)
        let dfg_tex = device.create_texture(&wgpu::TextureDescriptor {
            label: Some("studio_ibl_dfg_lut"),
            size: wgpu::Extent3d {
                width: DFG_LUT_SIZE,
                height: DFG_LUT_SIZE,
                depth_or_array_layers: 1,
            },
            mip_level_count: 1,
            sample_count: 1,
            dimension: wgpu::TextureDimension::D2,
            format,
            usage: wgpu::TextureUsages::TEXTURE_BINDING | wgpu::TextureUsages::COPY_DST,
            view_formats: &[],
        });

        let dfg_payload = if is_f16 {
            pack_rgba16f(&data.dfg_lut)
        } else {
            pack_rgba8_clamped(&data.dfg_lut)
        };
        queue.write_texture(
            wgpu::TexelCopyTextureInfo {
                texture: &dfg_tex,
                mip_level: 0,
                origin: wgpu::Origin3d::ZERO,
                aspect: wgpu::TextureAspect::All,
            },
            &dfg_payload,
            wgpu::TexelCopyBufferLayout {
                offset: 0,
                bytes_per_row: Some(DFG_LUT_SIZE * bytes_per_pixel),
                rows_per_image: Some(DFG_LUT_SIZE),
            },
            wgpu::Extent3d {
                width: DFG_LUT_SIZE,
                height: DFG_LUT_SIZE,
                depth_or_array_layers: 1,
            },
        );

        let dfg_view = dfg_tex.create_view(&wgpu::TextureViewDescriptor {
            label: Some("studio_ibl_dfg_lut_view"),
            dimension: Some(wgpu::TextureViewDimension::D2),
            ..Default::default()
        });

        // 4. Shared Linear Filtering ClampToEdge Sampler
        let ibl_sampler = device.create_sampler(&wgpu::SamplerDescriptor {
            label: Some("studio_ibl_sampler"),
            address_mode_u: wgpu::AddressMode::ClampToEdge,
            address_mode_v: wgpu::AddressMode::ClampToEdge,
            address_mode_w: wgpu::AddressMode::ClampToEdge,
            mag_filter: wgpu::FilterMode::Linear,
            min_filter: wgpu::FilterMode::Linear,
            mipmap_filter: wgpu::FilterMode::Linear,
            ..Default::default()
        });

        let bind_group_layout =
            device.create_bind_group_layout(&wgpu::BindGroupLayoutDescriptor {
                label: Some("studio_ibl_bgl"),
                entries: &[
                    wgpu::BindGroupLayoutEntry {
                        binding: 0,
                        visibility: wgpu::ShaderStages::FRAGMENT,
                        ty: wgpu::BindingType::Texture {
                            sample_type: wgpu::TextureSampleType::Float { filterable: true },
                            view_dimension: wgpu::TextureViewDimension::Cube,
                            multisampled: false,
                        },
                        count: None,
                    },
                    wgpu::BindGroupLayoutEntry {
                        binding: 1,
                        visibility: wgpu::ShaderStages::FRAGMENT,
                        ty: wgpu::BindingType::Texture {
                            sample_type: wgpu::TextureSampleType::Float { filterable: true },
                            view_dimension: wgpu::TextureViewDimension::Cube,
                            multisampled: false,
                        },
                        count: None,
                    },
                    wgpu::BindGroupLayoutEntry {
                        binding: 2,
                        visibility: wgpu::ShaderStages::FRAGMENT,
                        ty: wgpu::BindingType::Texture {
                            sample_type: wgpu::TextureSampleType::Float { filterable: true },
                            view_dimension: wgpu::TextureViewDimension::D2,
                            multisampled: false,
                        },
                        count: None,
                    },
                    wgpu::BindGroupLayoutEntry {
                        binding: 3,
                        visibility: wgpu::ShaderStages::FRAGMENT,
                        ty: wgpu::BindingType::Sampler(wgpu::SamplerBindingType::Filtering),
                        count: None,
                    },
                ],
            });

        let bind_group = device.create_bind_group(&wgpu::BindGroupDescriptor {
            label: Some("studio_ibl_bg"),
            layout: &bind_group_layout,
            entries: &[
                wgpu::BindGroupEntry {
                    binding: 0,
                    resource: wgpu::BindingResource::TextureView(&prefiltered_view),
                },
                wgpu::BindGroupEntry {
                    binding: 1,
                    resource: wgpu::BindingResource::TextureView(&irradiance_view),
                },
                wgpu::BindGroupEntry {
                    binding: 2,
                    resource: wgpu::BindingResource::TextureView(&dfg_view),
                },
                wgpu::BindGroupEntry {
                    binding: 3,
                    resource: wgpu::BindingResource::Sampler(&ibl_sampler),
                },
            ],
        });

        Self {
            bind_group_layout,
            bind_group,
        }
    }

    pub fn bind_group_layout(&self) -> &wgpu::BindGroupLayout {
        &self.bind_group_layout
    }

    pub fn bind_group(&self) -> &wgpu::BindGroup {
        &self.bind_group
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::time::Instant;

    fn f16_to_f32(bits: u16) -> f32 {
        let sign = ((bits & 0x8000) as u32) << 16;
        let exp = ((bits >> 10) & 0x1F) as i32;
        let mant = (bits & 0x03FF) as u32;

        if exp == 0 {
            if mant == 0 {
                return f32::from_bits(sign);
            }
            let val = (mant as f32) * 2.0_f32.powi(-24);
            return if sign != 0 { -val } else { val };
        }
        if exp == 31 {
            return if mant == 0 {
                if sign != 0 {
                    f32::NEG_INFINITY
                } else {
                    f32::INFINITY
                }
            } else {
                f32::NAN
            };
        }

        let f_exp = ((exp - 15 + 127) as u32) << 23;
        let f_mant = mant << 13;
        f32::from_bits(sign | f_exp | f_mant)
    }

    #[test]
    fn f32_to_f16_roundtrip_and_edge_cases() {
        let cases = [0.0_f32, 0.035, 0.14, 0.55, 1.0, 2.6, 3.4, 4.2, 65504.0];
        for v in cases {
            let h = f32_to_f16(v);
            let back = f16_to_f32(h);
            assert!(back.is_finite(), "f16 decode not finite for {v}");
            assert!(
                (back - v).abs() <= v.abs() * 0.002 + 1e-4,
                "f16 roundtrip drift: {v} -> 0x{h:04X} -> {back}"
            );
        }
        assert_eq!(f32_to_f16(f32::NAN), 0);
        assert!(f16_to_f32(f32_to_f16(f32::INFINITY)).is_finite());
    }

    #[test]
    fn studio_ibl_pmrem_irradiance_and_dfg_are_finite_neutral_and_physically_valid() {
        let start = Instant::now();
        let ibl = StudioIblData::generate();
        let elapsed_ms = start.elapsed().as_secs_f64() * 1000.0;
        eprintln!("[gates-shuttle-3d ibl test] StudioIblData::generate took {elapsed_ms:.2} ms");

        // 1. Verify PMREM cubemap mip structure, finiteness, and strictly neutral white/silver balance
        assert_eq!(ibl.prefiltered_mips.len(), PMREM_MIP_COUNT as usize);
        let mut pmrem_max_hdr = 0.0f32;
        let mut pmrem_max_chroma_delta = 0.0f32;

        for (mip, texels) in ibl.prefiltered_mips.iter().enumerate() {
            let size = (PMREM_BASE_SIZE >> mip).max(1) as usize;
            assert_eq!(texels.len(), 6 * size * size);

            for (idx, px) in texels.iter().enumerate() {
                for &c in px {
                    assert!(
                        c.is_finite() && c >= 0.0,
                        "non-finite or negative PMREM texel at mip={mip}, idx={idx}: {px:?}"
                    );
                    let encoded = f32_to_f16(c);
                    assert!(
                        f16_to_f32(encoded).is_finite(),
                        "non-finite f16 PMREM encoding at mip={mip}, idx={idx}"
                    );
                }
                let r = px[0];
                let b = px[2];
                let chroma_delta = (b - r).abs() / r.max(0.01);
                pmrem_max_chroma_delta = pmrem_max_chroma_delta.max(chroma_delta);
                assert!(
                    chroma_delta < 0.08,
                    "PMREM mip={mip} idx={idx} has blue/chroma cast: RGB=({r}, {}, {b}), delta={chroma_delta}",
                    px[1]
                );
                pmrem_max_hdr = pmrem_max_hdr.max(r.max(px[1]).max(b));
            }
        }
        assert!(
            pmrem_max_hdr > 2.0,
            "expected HDR softboxes > 2.0 in PMREM mip 0, got {pmrem_max_hdr}"
        );

        // 2. Verify Diffuse Irradiance cubemap faces: finite, positive, strictly neutral (zero blue cast)
        assert_eq!(
            ibl.irradiance_faces.len(),
            (6 * IRRADIANCE_SIZE * IRRADIANCE_SIZE) as usize
        );
        let mut irrad_min = f32::MAX;
        let mut irrad_max = 0.0f32;
        for (idx, px) in ibl.irradiance_faces.iter().enumerate() {
            for &c in px {
                assert!(
                    c.is_finite() && c >= 0.0,
                    "non-finite or negative irradiance texel at idx={idx}: {px:?}"
                );
            }
            let r = px[0];
            let b = px[2];
            let chroma_delta = (b - r).abs() / r.max(0.01);
            assert!(
                chroma_delta < 0.08,
                "irradiance idx={idx} has blue/chroma cast: RGB=({r}, {}, {b}), delta={chroma_delta}",
                px[1]
            );
            irrad_min = irrad_min.min(r);
            irrad_max = irrad_max.max(r);
        }
        assert!(
            irrad_max > irrad_min * 1.5,
            "expected directional studio contrast in irradiance cubemap (min={irrad_min}, max={irrad_max})"
        );

        // 3. Verify Split-Sum Karis DFG BRDF LUT: finite, energy bounds in [0, 1], monotonicity
        assert_eq!(ibl.dfg_lut.len(), (DFG_LUT_SIZE * DFG_LUT_SIZE) as usize);
        for (idx, px) in ibl.dfg_lut.iter().enumerate() {
            let scale = px[0];
            let bias = px[1];
            assert!(
                scale.is_finite() && bias.is_finite(),
                "non-finite DFG LUT entry at idx={idx}: {px:?}"
            );
            assert!(
                (0.0..=1.0).contains(&scale) && (0.0..=1.0).contains(&bias),
                "DFG entry out of [0,1] bounds at idx={idx}: scale={scale}, bias={bias}"
            );
            assert!(
                scale + bias <= 1.02,
                "DFG energy conservation violated at idx={idx}: scale+bias={}",
                scale + bias
            );
        }

        let sample_dfg = |n_dot_v: f32, roughness: f32| -> (f32, f32) {
            let x = ((n_dot_v * DFG_LUT_SIZE as f32) as u32).min(DFG_LUT_SIZE - 1);
            let y = ((roughness * DFG_LUT_SIZE as f32) as u32).min(DFG_LUT_SIZE - 1);
            let px = ibl.dfg_lut[(y * DFG_LUT_SIZE + x) as usize];
            (px[0], px[1])
        };

        // At NdotV = 0.9, roughness = 0.1: scale near 1, bias very small, total energy in (0.9, 1.0]
        let (s_smooth, b_smooth) = sample_dfg(0.9, 0.1);
        assert!(
            s_smooth > 0.90 && s_smooth <= 1.0,
            "expected smooth normal-incidence DFG scale > 0.90, got {s_smooth}"
        );
        assert!(
            b_smooth >= 0.0 && b_smooth < 0.05,
            "expected smooth normal-incidence DFG bias < 0.05, got {b_smooth}"
        );

        // Grazing angle (NdotV = 0.1, roughness = 0.1) has higher Fresnel bias than normal incidence
        let (s_grazing, b_grazing) = sample_dfg(0.1, 0.1);
        assert!(
            b_grazing > b_smooth + 0.15,
            "expected Fresnel DFG bias to increase at grazing angles (grazing={b_grazing}, normal={b_smooth})"
        );
        assert!(
            s_smooth > s_grazing,
            "expected DFG scale to decrease at grazing angles (normal={s_smooth}, grazing={s_grazing})"
        );

        // Higher roughness at NdotV = 0.9 reduces single-scattering scale monotonically
        let (s_mid, _) = sample_dfg(0.9, 0.5);
        let (s_rough, _) = sample_dfg(0.9, 0.9);
        assert!(
            s_smooth > s_mid && s_mid > s_rough,
            "expected DFG scale monotonic decrease with roughness: 0.1={s_smooth}, 0.5={s_mid}, 0.9={s_rough}"
        );

        eprintln!(
            "[gates-shuttle-3d ibl test] OK: pmrem_max_hdr={pmrem_max_hdr:.2}, max_chroma_delta={pmrem_max_chroma_delta:.4}, irrad=[{irrad_min:.3}, {irrad_max:.3}], dfg(0.9,0.1)=({s_smooth:.3},{b_smooth:.4})"
        );
    }
}
