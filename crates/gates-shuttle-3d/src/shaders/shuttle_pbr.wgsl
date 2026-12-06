// GATES Shuttle 3D — AAA Baked glTF 2.0 PBR + Real Prefiltered Studio IBL (PMREM + Irradiance + DFG LUT)
// Pitch-black zero-blue space + Real Studio Cyclorama PMREM Cubemap + Split-Sum Karis DFG Multi-Scattering IBL
// + Gently Balanced Neutral-White Linear Strip Softboxes (Karis UE4)
// + MikkTSpace Tangent-Space Normal Mapping + Deep Raytraced Cycles AO (ORM.r)
// + Resolution-Independent 3D Procedural Micro-Finish (ZERO fake panel lines, ZERO glossy plastic clearcoat).
// Outputs AgX filmic tonemapped, linear->sRGB, premultiplied RGBA8.

const PI: f32 = 3.14159265359;

struct FrameUniforms {
    view_proj: mat4x4<f32>,
    model: mat4x4<f32>,
    normal_mat: mat4x4<f32>,
    light_view_proj: mat4x4<f32>,
    camera_pos: vec4<f32>,     // xyz = camera world pos, w = thrust (0..1)
    emitter_l: vec4<f32>,      // xyz = world-space left nozzle emitter, w = time_sec
    emitter_r: vec4<f32>,      // xyz = world-space right nozzle emitter, w = has_normal_tex (1.0/0.0)
    camera_right: vec4<f32>,   // xyz = camera right basis, w = has_ao_tex (1.0/0.0)
    camera_up: vec4<f32>,      // xyz = camera up basis, w = normal_scale
};

@group(0) @binding(0)
var<uniform> u: FrameUniforms;

@group(1) @binding(0)
var base_color_tex: texture_2d<f32>;

@group(1) @binding(1)
var normal_tex: texture_2d<f32>;

@group(1) @binding(2)
var orm_tex: texture_2d<f32>;

@group(1) @binding(3)
var tex_sampler: sampler;

@group(1) @binding(4)
var shadow_map: texture_depth_2d;

@group(1) @binding(5)
var shadow_sampler: sampler_comparison;

@group(2) @binding(0)
var prefiltered_env: texture_cube<f32>;

@group(2) @binding(1)
var irradiance_env: texture_cube<f32>;

@group(2) @binding(2)
var dfg_lut: texture_2d<f32>;

@group(2) @binding(3)
var ibl_sampler: sampler;

struct VertexInput {
    @location(0) position: vec3<f32>,
    @location(1) normal: vec3<f32>,
    @location(2) base_color: vec4<f32>,
    @location(3) metallic_roughness: vec2<f32>,
    @location(4) emissive: vec3<f32>,
    @location(5) uv: vec2<f32>,
    @location(6) tangent: vec4<f32>,
};

struct VertexOutput {
    @builtin(position) clip_pos: vec4<f32>,
    @location(0) world_pos: vec3<f32>,
    @location(1) world_normal: vec3<f32>,
    @location(2) base_color: vec4<f32>,
    @location(3) metallic_roughness: vec2<f32>,
    @location(4) emissive: vec3<f32>,
    @location(5) local_pos: vec3<f32>,
    @location(6) uv: vec2<f32>,
    @location(7) world_tangent: vec4<f32>,
};

@vertex
fn vs_shadow(in: VertexInput) -> @builtin(position) vec4<f32> {
    let world_p = u.model * vec4<f32>(in.position, 1.0);
    return u.light_view_proj * world_p;
}

@vertex
fn vs_main(in: VertexInput) -> VertexOutput {
    var out: VertexOutput;
    let world_p = u.model * vec4<f32>(in.position, 1.0);
    out.clip_pos = u.view_proj * world_p;
    out.world_pos = world_p.xyz;
    let n = (u.normal_mat * vec4<f32>(in.normal, 0.0)).xyz;
    out.world_normal = normalize(n);
    let t = (u.normal_mat * vec4<f32>(in.tangent.xyz, 0.0)).xyz;
    out.world_tangent = vec4<f32>(normalize(t), in.tangent.w);
    out.base_color = in.base_color;
    out.metallic_roughness = in.metallic_roughness;
    out.emissive = in.emissive;
    out.local_pos = in.position;
    out.uv = in.uv;
    return out;
}

fn distribution_ggx_alpha(n_dot_h: f32, a: f32) -> f32 {
    let a2 = a * a;
    let denom = (n_dot_h * n_dot_h) * (a2 - 1.0) + 1.0;
    return a2 / max(PI * denom * denom, 0.0001);
}

fn geometry_schlick_ggx(n_dot_v: f32, roughness: f32) -> f32 {
    let r = roughness + 1.0;
    let k = (r * r) * 0.125;
    return n_dot_v / max(n_dot_v * (1.0 - k) + k, 0.0001);
}

fn geometry_smith(n_dot_v: f32, n_dot_l: f32, roughness: f32) -> f32 {
    return geometry_schlick_ggx(n_dot_v, roughness) * geometry_schlick_ggx(n_dot_l, roughness);
}

fn fresnel_schlick(cos_theta: f32, f0: vec3<f32>) -> vec3<f32> {
    let t = clamp(1.0 - cos_theta, 0.0, 1.0);
    let t2 = t * t;
    return f0 + (vec3<f32>(1.0) - f0) * (t2 * t2 * t);
}

fn fresnel_schlick_roughness(cos_theta: f32, f0: vec3<f32>, roughness: f32) -> vec3<f32> {
    let t = clamp(1.0 - cos_theta, 0.0, 1.0);
    let t2 = t * t;
    let max_spec = max(vec3<f32>(1.0 - roughness), f0);
    return f0 + (max_spec - f0) * (t2 * t2 * t);
}

// Unreal Engine 4 / Brian Karis Representative-Point Linear Tube / Strip Softbox Area Light:
// - Specular: closest point on line segment [seg_a, seg_b] to reflection ray R = reflect(-v, n),
//   shifted by tube_radius -> paints clean satin-matte aerospace studio highlights along faceted
//   ceramic chine planes, dry woven carbon, and brushed titanium/bronze nozzles (ZERO clearcoat).
// - Diffuse: 3-point soft tube irradiance (0.15, 0.50, 0.85) with deep Cycles AO crevice
//   darkening (mix(0.16, 1.0, ao)) and ZERO blue tint.
fn eval_strip_light(
    world_pos: vec3<f32>,
    n: vec3<f32>,
    v: vec3<f32>,
    seg_a: vec3<f32>,
    seg_b: vec3<f32>,
    tube_radius: f32,
    radiance: vec3<f32>,
    diffuse_scale: f32,
    albedo: vec3<f32>,
    metallic: f32,
    roughness: f32,
    f0: vec3<f32>,
    diffuse_ao: f32,
    spec_ao: f32,
) -> vec3<f32> {
    let n_dot_v = max(dot(n, v), 0.001);

    // 1. Soft 3-sample diffuse tube irradiance (0.15, 0.50, 0.85)
    var diff_accum = 0.0;

    let p0 = mix(seg_a, seg_b, 0.15) - world_pos;
    let d0_sq = dot(p0, p0);
    let d0 = sqrt(max(d0_sq, 0.0001));
    diff_accum += max(dot(n, p0 / d0), 0.0) * (5.6 / (d0_sq + 1.8));

    let p1 = mix(seg_a, seg_b, 0.50) - world_pos;
    let d1_sq = dot(p1, p1);
    let d1 = sqrt(max(d1_sq, 0.0001));
    diff_accum += max(dot(n, p1 / d1), 0.0) * (5.6 / (d1_sq + 1.8));

    let p2 = mix(seg_a, seg_b, 0.85) - world_pos;
    let d2_sq = dot(p2, p2);
    let d2 = sqrt(max(d2_sq, 0.0001));
    diff_accum += max(dot(n, p2 / d2), 0.0) * (5.6 / (d2_sq + 1.8));

    let diff_irrad = diff_accum * (1.0 / 3.0);
    let f_diff = fresnel_schlick_roughness(n_dot_v, f0, roughness);
    let kd = (vec3<f32>(1.0) - f_diff) * (1.0 - metallic);
    let diffuse = kd * albedo * (radiance * (diff_irrad * 0.44 * diffuse_scale * diffuse_ao));

    // 2. Karis Closest-Point-on-Segment Tube Specular (Pure Satin-Matte Base GGX, NO Clearcoat)
    let r = reflect(-v, n);
    let l0 = seg_a - world_pos;
    let l1 = seg_b - world_pos;
    let ld = l1 - l0;

    let r_dot_l0 = dot(r, l0);
    let r_dot_ld = dot(r, ld);
    let l0_dot_ld = dot(l0, ld);
    let ld_len_sq = max(dot(ld, ld), 0.0001);
    let t_den = max(ld_len_sq - r_dot_ld * r_dot_ld, 0.0001);
    let t_closest = clamp((r_dot_l0 * r_dot_ld - l0_dot_ld) / t_den, 0.0, 1.0);
    let closest_seg = l0 + t_closest * ld;

    // Representative point shifted by tube_radius toward reflection ray R
    let center_to_ray = dot(closest_seg, r) * r - closest_seg;
    let c_len = length(center_to_ray);
    let closest_pt = closest_seg + center_to_ray * clamp(tube_radius / max(c_len, 0.0001), 0.0, 1.0);
    let dist_spec = max(length(closest_pt), 0.05);
    let l_spec = closest_pt / dist_spec;

    let n_dot_l = max(dot(n, l_spec), 0.0);
    var specular_total = vec3<f32>(0.0);
    if n_dot_l > 0.0 {
        let h = normalize(v + l_spec);
        let n_dot_h = max(dot(n, h), 0.0);
        let h_dot_v = max(dot(h, v), 0.0);

        let spec_atten = 5.4 / (dist_spec * dist_spec + 1.8);

        // Base GGX specular with Karis tube roughness broadening & smooth ribbon energy
        let a = roughness * roughness;
        let a_prime = clamp(a + tube_radius / (2.0 * dist_spec), 0.022, 1.0);
        let tube_norm = clamp(a / a_prime, 0.22, 1.0);
        let ndf = distribution_ggx_alpha(n_dot_h, a_prime);
        let g = geometry_smith(n_dot_v, n_dot_l, roughness);
        let f = fresnel_schlick(h_dot_v, f0);
        let base_spec = (ndf * g * f * tube_norm) / max(4.0 * n_dot_v * n_dot_l, 0.001);
        specular_total += base_spec * radiance * (n_dot_l * spec_atten);
    }

    return diffuse + specular_total * spec_ao;
}

// Resolution-independent 3D hash & value noise for subtle micro-roughness / brushed-metal grain
// (strictly micro-finish only: ZERO fake panel lines, ZERO painted stripes).
fn hash31(p: vec3<f32>) -> f32 {
    var q = fract(p * 0.1031);
    q += dot(q, q.yzx + vec3<f32>(33.33));
    return fract((q.x + q.y) * q.z);
}

fn noise3(p: vec3<f32>) -> f32 {
    let i = floor(p);
    let f = fract(p);
    let u = f * f * (3.0 - 2.0 * f);

    let n000 = hash31(i + vec3<f32>(0.0, 0.0, 0.0));
    let n100 = hash31(i + vec3<f32>(1.0, 0.0, 0.0));
    let n010 = hash31(i + vec3<f32>(0.0, 1.0, 0.0));
    let n110 = hash31(i + vec3<f32>(1.0, 1.0, 0.0));
    let n001 = hash31(i + vec3<f32>(0.0, 0.0, 1.0));
    let n101 = hash31(i + vec3<f32>(1.0, 0.0, 1.0));
    let n011 = hash31(i + vec3<f32>(0.0, 1.0, 1.0));
    let n111 = hash31(i + vec3<f32>(1.0, 1.0, 1.0));

    let nx00 = mix(n000, n100, u.x);
    let nx10 = mix(n010, n110, u.x);
    let nx01 = mix(n001, n101, u.x);
    let nx11 = mix(n011, n111, u.x);

    let nxy0 = mix(nx00, nx10, u.y);
    let nxy1 = mix(nx01, nx11, u.y);
    return mix(nxy0, nxy1, u.z);
}

// Procedural structural cavity AO calibrated 1:1 to normalized v6.3 pure-CAD coordinates (`260mm -> 2.0`):
// Sculpted velvet shadows in the twin nacelle valleys flanking the dorsal spine, outer nacelle-wing fillets,
// and rear cowl-to-nozzle circular mouth recesses!
fn eval_procedural_ao(local_pos: vec3<f32>, n: vec3<f32>) -> f32 {
    let ax = abs(local_pos.x);
    let y = local_pos.y;
    let z = local_pos.z;

    // 1. Deep sculpted valley between dorsal spine & twin nacelle crowns (|x| ≈ 0.088 = 11.4mm)
    let spine_x = exp(-pow((ax - 0.088) / 0.044, 2.0));
    let spine_y = smoothstep(-0.74, -0.58, y) * (1.0 - smoothstep(0.14, 0.30, y));
    let spine_z = smoothstep(0.010, 0.068, z);
    let spine_cavity = 0.52 * spine_x * spine_y * spine_z;

    // 2. Outer nacelle-to-wing fillet crease (|x| ≈ 0.312 = 40.5mm)
    let nacelle_x = exp(-pow((ax - 0.312) / 0.052, 2.0));
    let nacelle_y = smoothstep(-0.82, -0.64, y) * (1.0 - smoothstep(-0.14, 0.06, y));
    let nacelle_cavity = 0.40 * nacelle_x * nacelle_y;

    // 3. Rear white-cowl-to-nozzle circular mouth recess (y ≈ -0.68 = -88mm)
    let collar_y = exp(-pow((y + 0.68) / 0.048, 2.0));
    let collar_x = 1.0 - smoothstep(0.29, 0.38, ax);
    let collar_cavity = 0.48 * collar_y * collar_x;

    // 4. Hemisphere grounding (deeper shadows on underside & shadow-facing curves)
    let hemi_ao = 0.58 + 0.42 * clamp(n.z * 0.5 + 0.5, 0.0, 1.0);

    let crevice_ao = clamp(1.0 - spine_cavity - nacelle_cavity - collar_cavity, 0.34, 1.0);
    return clamp(crevice_ao * hemi_ao, 0.30, 1.0);
}

// AgX Default Contrast Filmic Tonemapping (Troy Sobotka / Blender 4.x / Three.js AgX):
// Preserves crisp neutral ivory-white satin ceramic without harsh clipping and keeps
// vivid safety orange saturated without skewing yellow.
fn agx_default_contrast_approx(x: vec3<f32>) -> vec3<f32> {
    let x2 = x * x;
    let x4 = x2 * x2;
    return 15.5 * x4 * x2
        - 40.14 * x4 * x
        + 31.96 * x4
        - 6.868 * x2 * x
        + 0.4298 * x2
        + 0.1191 * x
        - 0.00232;
}

fn agx_tonemap(x: vec3<f32>) -> vec3<f32> {
    // Column-major Rec.709 -> AgX Inset matrix
    let agx_mat = mat3x3<f32>(
        vec3<f32>(0.842479062253094, 0.0423282422610123, 0.0423756549057051),
        vec3<f32>(0.0784335999999992, 0.878468636469772, 0.0784336),
        vec3<f32>(0.0792237451477643, 0.0791661274605434, 0.879142973793104),
    );
    // Column-major AgX Outset (inverse inset) matrix
    let agx_mat_inv = mat3x3<f32>(
        vec3<f32>(1.19687900512017, -0.0528968517574562, -0.0529716355144438),
        vec3<f32>(-0.0980208811401368, 1.15190312990417, -0.0980434501171241),
        vec3<f32>(-0.0990297440797205, -0.0989611768448433, 1.15107367264116),
    );

    let min_ev = -12.47393;
    let max_ev = 4.026069;

    var val = agx_mat * max(x, vec3<f32>(0.0));
    val = clamp(log2(max(val, vec3<f32>(1e-10))), vec3<f32>(min_ev), vec3<f32>(max_ev));
    val = (val - min_ev) / (max_ev - min_ev);
    val = agx_default_contrast_approx(val);
    val = agx_mat_inv * val;
    val = clamp(val, vec3<f32>(0.0), vec3<f32>(1.0));

    // Punchy dark-studio automotive look (luminous ivory highlights, velvety shadows, vivid burnt-orange)
    let luma = dot(val, vec3<f32>(0.2126, 0.7152, 0.0722));
    val = pow(val, vec3<f32>(1.13));
    val = clamp(vec3<f32>(luma) + (val - vec3<f32>(luma)) * 1.14, vec3<f32>(0.0), vec3<f32>(1.0));

    // AgX curve outputs ~2.2 display-encoded space; convert back to linear before exact linear_to_srgb
    return pow(val, vec3<f32>(2.2));
}

fn linear_to_srgb_ch(c: f32) -> f32 {
    let x = clamp(c, 0.0, 1.0);
    if x <= 0.0031308 {
        return x * 12.92;
    }
    return 1.055 * pow(x, 1.0 / 2.4) - 0.055;
}

fn linear_to_srgb(c: vec3<f32>) -> vec3<f32> {
    return vec3<f32>(
        linear_to_srgb_ch(c.r),
        linear_to_srgb_ch(c.g),
        linear_to_srgb_ch(c.b),
    );
}

// Soft 9-tap hardware bilinear PCF shadow lookup from the 1024x1024 LOW Raking Key-Light shadow map.
// Casts long sculptural 3D shadows from dorsal spine & nacelles across right flank with silky penumbra!
fn eval_key_shadow(world_pos: vec3<f32>, n: vec3<f32>) -> f32 {
    let light_dir = normalize(vec3<f32>(-2.70, 0.55, 0.94));
    let ndl = max(dot(n, light_dir), 0.0);
    let bias_offset = n * mix(0.024, 0.008, ndl);
    let light_clip = u.light_view_proj * vec4<f32>(world_pos + bias_offset, 1.0);
    let ndc = light_clip.xyz / max(light_clip.w, 1e-5);
    let uv = vec2<f32>(ndc.x * 0.5 + 0.5, 0.5 - ndc.y * 0.5);
    let depth = ndc.z - 0.0032;

    let in_bounds = uv.x >= 0.002 && uv.x <= 0.998 && uv.y >= 0.002 && uv.y <= 0.998 && depth >= 0.0 && depth <= 1.0;
    let clamped_uv = clamp(uv, vec2<f32>(0.002), vec2<f32>(0.998));
    let clamped_d = clamp(depth, 0.0, 1.0);

    // Wide 9-tap softbox penumbra kernel (3.2 texels on 1024x1024)
    let texel = 3.2 / 1024.0;
    var sum = 0.0;
    sum += textureSampleCompare(shadow_map, shadow_sampler, clamped_uv + vec2<f32>(-texel, -texel), clamped_d);
    sum += textureSampleCompare(shadow_map, shadow_sampler, clamped_uv + vec2<f32>( 0.0,   -texel), clamped_d);
    sum += textureSampleCompare(shadow_map, shadow_sampler, clamped_uv + vec2<f32>( texel, -texel), clamped_d);
    sum += textureSampleCompare(shadow_map, shadow_sampler, clamped_uv + vec2<f32>(-texel,  0.0  ), clamped_d);
    sum += textureSampleCompare(shadow_map, shadow_sampler, clamped_uv,                              clamped_d);
    sum += textureSampleCompare(shadow_map, shadow_sampler, clamped_uv + vec2<f32>( texel,  0.0  ), clamped_d);
    sum += textureSampleCompare(shadow_map, shadow_sampler, clamped_uv + vec2<f32>(-texel,  texel), clamped_d);
    sum += textureSampleCompare(shadow_map, shadow_sampler, clamped_uv + vec2<f32>( 0.0,    texel), clamped_d);
    sum += textureSampleCompare(shadow_map, shadow_sampler, clamped_uv + vec2<f32>( texel,  texel), clamped_d);

    let pcf = sum * (1.0 / 9.0);
    return select(1.0, mix(0.06, 1.0, pcf), in_bounds);
}

@fragment
fn fs_main(in: VertexOutput, @builtin(front_facing) is_front: bool) -> @location(0) vec4<f32> {
    // Sample baked glTF 2.0 PBR textures unconditionally for uniform control flow
    let tex_base = textureSample(base_color_tex, tex_sampler, in.uv);
    let tex_normal_raw = textureSample(normal_tex, tex_sampler, in.uv).xyz * 2.0 - 1.0;
    let tex_orm = textureSample(orm_tex, tex_sampler, in.uv);

    var n = normalize(in.world_normal);
    if !is_front {
        n = -n;
    }

    // MikkTSpace Tangent-Space Normal Mapping (glTF OpenGL +Y convention)
    if u.emitter_r.w > 0.5 {
        let t_ortho = in.world_tangent.xyz - n * dot(in.world_tangent.xyz, n);
        let t_len_sq = dot(t_ortho, t_ortho);
        if t_len_sq > 1e-6 {
            let t = t_ortho * inverseSqrt(t_len_sq);
            let b = cross(n, t) * in.world_tangent.w;
            let ns = u.camera_up.w;
            let tn = vec3<f32>(tex_normal_raw.x * ns, tex_normal_raw.y * ns, tex_normal_raw.z);
            n = normalize(t * tn.x + b * tn.y + n * tn.z);
        }
    }

    let v = normalize(u.camera_pos.xyz - in.world_pos);
    let n_dot_v = max(dot(n, v), 0.001);

    // glTF 2.0 PBR material factors * baked textures (base_color_tex is Rgba8UnormSrgb -> linear)
    var albedo = max(in.base_color.rgb * tex_base.rgb, vec3<f32>(0.0));
    let alpha = clamp(in.base_color.a * tex_base.a, 0.0, 1.0);
    let metallic = clamp(in.metallic_roughness.x * tex_orm.b, 0.0, 1.0);
    let base_roughness = clamp(in.metallic_roughness.y * tex_orm.g, 0.04, 1.0);
    let luma = dot(albedo, vec3<f32>(0.2126, 0.7152, 0.0722));

    // Tactile Aerospace PBR Material Response (v6.2 — Luxury Aerospace Studio Calibration):
    //   - White ceramic: luminous Porsche-Chalk / SpaceX Dragon satin ceramic with subtle Fresnel micro-sheen
    //   - Obsidian carbon: deep jet-black with ultra-fine 2x2 diagonal twill weave sheen
    //   - Smoked titanium: dark CNC lathe-turned gunmetal-titanium with crisp machined rings (ZERO copper wash!)
    //   - Orange inlays: deeply saturated matte-anodized aerospace vermilion-orange (ZERO salmon glare!)
    var roughness = base_roughness;
    var carbon_veil_damp = 1.0;
    var ceramic_glaze = 0.0;
    var rim_damp = 1.0;
    var spec_ibl_damp = 1.0;
    var f0_dielectric = vec3<f32>(0.04);
    let is_orange_accent = metallic < 0.15 && albedo.r > 0.30 && albedo.r > albedo.g * 2.5 && albedo.b < 0.08;

    if is_orange_accent {
        // Deep vivid aerospace burnt-orange (zero white specular washout -> zero salmon-pink!)
        albedo = vec3<f32>(albedo.r * 1.42, albedo.g * 0.56, albedo.b * 0.15);
        roughness = clamp(base_roughness + 0.12, 0.44, 0.58);
        f0_dielectric = vec3<f32>(0.010);
        rim_damp = 0.12;
        spec_ibl_damp = 0.30;
    } else if metallic > 0.52 {
        // Circumferential CNC lathe-turned micro-grain on dark smoked-titanium twin nozzles
        let lathe_ring = sin(in.local_pos.y * 460.0) * 0.5 + 0.5;
        let brush_grain = noise3(vec3<f32>(
            in.local_pos.x * 185.0,
            in.local_pos.y * 32.0,
            in.local_pos.z * 185.0,
        )) * 2.0 - 1.0;
        roughness = clamp(base_roughness - 0.08 + brush_grain * 0.022 + (lathe_ring - 0.5) * 0.020, 0.14, 0.82);

        // Subtle dark heat-temper sheen on rear bell (stays dark smoked titanium, NOT bright copper!)
        if in.local_pos.y < -0.80 {
            let heat_mask = smoothstep(-0.80, -0.94, in.local_pos.y);
            let temper_var = noise3(vec3<f32>(
                in.local_pos.x * 46.0,
                in.local_pos.y * 20.0,
                in.local_pos.z * 46.0,
            ));
            let bronze_tint = mix(
                vec3<f32>(1.02, 0.94, 0.88),
                vec3<f32>(1.06, 0.91, 0.80),
                temper_var,
            );
            albedo *= mix(vec3<f32>(1.0), bronze_tint, heat_mask * 0.35);
        }
    } else if metallic < 0.38 && luma < 0.12 {
        // Deep velvety obsidian carbon composite + ultra-fine 2x2 diagonal twill weave
        albedo *= 0.38;
        carbon_veil_damp = 0.54;
        let u_w = (in.local_pos.x + in.local_pos.y) * 440.0;
        let v_w = (in.local_pos.x - in.local_pos.y + in.local_pos.z) * 440.0;
        let twill = sin(u_w) * cos(v_w);
        let cn = noise3(in.local_pos * 160.0) * 2.0 - 1.0;
        // Dorsal spine (`metallic ~ 0.30`) gleams crisply like sculpted aerospace composite
        let spine_boost = smoothstep(0.18, 0.30, metallic);
        roughness = clamp(base_roughness - spine_boost * 0.06 + twill * 0.032 + cn * 0.016, 0.24, 0.64);
        albedo *= (1.0 + twill * 0.08);
    } else if metallic < 0.15 && luma > 0.45 {
        // Luminous tactile hard-baked aerospace satin ceramic (crisp ivory-white lit facets, clean cool-slate shadows!)
        albedo *= 1.34;
        ceramic_glaze = 0.16;
        let tooth = (noise3(in.local_pos * 180.0) * 0.65 + noise3(in.local_pos * 360.0) * 0.35) * 2.0 - 1.0;
        roughness = clamp(base_roughness - 0.06 + tooth * 0.015, 0.28, 0.44);
    }

    let f0 = mix(f0_dielectric, albedo, metallic);

    // Real 2048x2048 Raytraced Blender Cycles AO (`tex_orm.r`) when present -> clean studio crevices, zero mud!
    let ao = select(
        eval_procedural_ao(in.local_pos, n),
        clamp(tex_orm.r, 0.0, 1.0),
        u.camera_right.w > 0.5,
    );
    let diffuse_ao = mix(0.20, 1.0, ao);
    let spec_ao = mix(0.28, 1.0, ao) * carbon_veil_damp;

    // Hardware 9-tap PCF directional shadow factor from the LOW Raking Left-Side Key Light!
    let key_shadow = eval_key_shadow(in.world_pos, n);

    var color = vec3<f32>(0.0);

    // 1. SINGLE HERO RAKING KEY STRIP (~19 deg grazing elevation from Left-Front!) + 1024x1024 Soft PCF Shadow Map
    //    Carves rich sculptural 3D relief across fuselage ridge, twin nacelle domes & valleys (ZERO flat front fill!)
    let key_contrib = eval_strip_light(
        in.world_pos,
        n,
        v,
        vec3<f32>(-2.80, -1.20, 0.84),
        vec3<f32>(-2.50,  1.85, 1.06),
        0.18,
        vec3<f32>(5.65, 5.50, 5.24),
        1.14,
        albedo,
        metallic,
        roughness,
        f0,
        diffuse_ao,
        spec_ao,
    );
    color += key_contrib * key_shadow;

    // 2. PURE SPECULAR RIGHT SILHOUETTE RIM (diffuse_scale = 0.018 -> carves razor edge highlight WITHOUT filling shadow!)
    color += eval_strip_light(
        in.world_pos,
        n,
        v,
        vec3<f32>(2.85, -1.30, 0.34),
        vec3<f32>(2.55,  1.50, 0.42),
        0.11,
        vec3<f32>(2.35, 2.42, 2.58),
        0.018,
        albedo,
        metallic,
        roughness,
        f0,
        diffuse_ao,
        spec_ao,
    );

    // 3. PURE SPECULAR AFT ENGINE RING STRIP (paints sharp metallic reflections on dark CNC nozzles, ZERO hull wash!)
    color += eval_strip_light(
        in.world_pos,
        n,
        v,
        vec3<f32>(-1.15, -2.20, 0.62),
        vec3<f32>( 1.15, -2.20, 0.62),
        0.13,
        vec3<f32>(2.85, 2.75, 2.62),
        0.025,
        albedo,
        metallic,
        roughness,
        f0,
        diffuse_ao,
        spec_ao,
    );

    // 4. PURE SPECULAR NOSE-EDGE RIM (silver bevel on obsidian nose cone & carbon leading edge, ZERO flat fill!)
    color += eval_strip_light(
        in.world_pos,
        n,
        v,
        vec3<f32>(-1.05, 2.40, 0.42),
        vec3<f32>( 1.05, 2.40, 0.42),
        0.12,
        vec3<f32>(2.15, 2.20, 2.30),
        0.015,
        albedo,
        metallic,
        roughness,
        f0,
        diffuse_ao,
        spec_ao,
    );

    // Crisp grazing silhouette rim (pure neutral silver-white, dampened on matte orange inlays!)
    let rim_fresnel = pow(clamp(1.0 - n_dot_v, 0.0, 1.0), 3.6)
        * (0.28 + 0.72 * smoothstep(-0.25, 0.70, n.y))
        * mix(0.24, 0.56, metallic)
        * rim_damp;
    color += vec3<f32>(0.96, 0.98, 1.00) * (rim_fresnel * spec_ao);

    // 5. Real Prefiltered Studio IBL — Deep 6:1 Chiaroscuro Ambient (ZERO flat milky fill!)
    let r_vec = reflect(-v, n);
    let irradiance = textureSample(irradiance_env, ibl_sampler, n).rgb;
    let prefiltered = textureSampleLevel(prefiltered_env, ibl_sampler, r_vec, roughness * 5.0).rgb;
    let env_brdf = textureSample(
        dfg_lut,
        ibl_sampler,
        vec2<f32>(clamp(n_dot_v, 0.001, 0.999), clamp(roughness, 0.001, 0.999)),
    ).rg;

    let fss_ess = f0 * env_brdf.x + vec3<f32>(env_brdf.y);
    let ess = env_brdf.x + env_brdf.y;
    let ems = max(1.0 - ess, 0.0);
    let f_avg = f0 + (vec3<f32>(1.0) - f0) * (1.0 / 21.0);
    let fms_ems = (fss_ess * f_avg / max(vec3<f32>(1.0) - f_avg * ems, vec3<f32>(0.001))) * ems;
    let k_spec_ibl = fss_ess + fms_ems;

    let kd_ibl = (vec3<f32>(1.0) - k_spec_ibl) * (1.0 - metallic);
    // Balanced cool-slate studio shadow ambient (0.072) -> deep velvety shadows while keeping right wing readable!
    let shadow_tint = vec3<f32>(0.91, 0.96, 1.04);
    let diffuse_ibl = kd_ibl * albedo * (irradiance * shadow_tint * 0.072) * diffuse_ao;
    let specular_ibl = prefiltered * k_spec_ibl * (spec_ao * spec_ibl_damp * mix(0.88, 1.75, metallic));
    color += diffuse_ibl + specular_ibl;

    // Subtle crisp satin ceramic secondary reflection lobe (hard-baked composite sheen, NOT wet clearcoat!)
    if ceramic_glaze > 0.0 {
        let prefiltered_sheen = textureSampleLevel(prefiltered_env, ibl_sampler, r_vec, 0.18 * 5.0).rgb;
        let fresnel_sheen = 0.03 + 0.97 * pow(clamp(1.0 - n_dot_v, 0.0, 1.0), 4.5);
        color += prefiltered_sheen * (fresnel_sheen * ceramic_glaze * spec_ao * mix(0.22, 1.0, key_shadow));
    }

    // 6. Focused Golden-Amber Exit-Lip Bounce on Dark CNC Nozzles (matches Owner Icon fiery nozzle rim!)
    let thrust = clamp(u.camera_pos.w, 0.0, 1.0);
    if thrust > 0.01 && in.local_pos.y < -0.80 {
        let aft_mask = smoothstep(-0.80, -0.95, in.local_pos.y);
        let to_l = u.emitter_l.xyz - in.world_pos;
        let to_r = u.emitter_r.xyz - in.world_pos;
        let dl = length(to_l);
        let dr = length(to_r);
        let glow_l = exp(-dl * dl * 38.0) * (0.18 + 0.82 * max(dot(n, to_l / max(dl, 0.001)), 0.0));
        let glow_r = exp(-dr * dr * 38.0) * (0.18 + 0.82 * max(dot(n, to_r / max(dr, 0.001)), 0.0));
        let rim_bounce = (glow_l + glow_r) * aft_mask * thrust;
        let fire_col = vec3<f32>(1.00, 0.46, 0.06);
        color += mix(albedo * 0.40, vec3<f32>(0.90, 0.64, 0.40), metallic) * fire_col * (rim_bounce * 0.68);
    }

    // 7. Emissive surface accents
    color += in.emissive;

    // Punchy high-contrast filmic AgX calibration -> exact sRGB -> premultiplied alpha
    let mapped = agx_tonemap(color * 1.32);
    let srgb = linear_to_srgb(mapped);
    return vec4<f32>(srgb * alpha, alpha);
}
