// GATES Shuttle 3D — Silky-Fluid Volumetric Rocket Exhaust Plume Shader
// Zero confetti dot particles. 5 cohesive volumetric layers per nozzle (10 total instances):
//   kind = 3.0 : Soft Feathery Outer Volumetric Glow Aura (Gaussian atmospheric bloom)
//   kind = 2.0 : Primary & Secondary Fluid Supersonic Jet Body (domain-warped laminar streaks)
//   kind = 4.0 : Nozzle Mouth Circular Halo Disc (incandescent white-gold aperture glow)
//   kind = 1.0 : Full-Throat Incandescent White-Yellow Core (#FFFFF5 -> #FFE578, zero throat gap)
// Rendered in the same 4x MSAA pass right after the opaque hull (depth test Less, no depth write).

struct FrameUniforms {
    view_proj: mat4x4<f32>,
    model: mat4x4<f32>,
    normal_mat: mat4x4<f32>,
    light_view_proj: mat4x4<f32>,
    camera_pos: vec4<f32>,     // xyz = camera world pos, w = thrust (0..1)
    emitter_l: vec4<f32>,      // xyz = world-space left nozzle emitter, w = time_sec
    emitter_r: vec4<f32>,      // xyz = world-space right nozzle emitter, w = exhaust_scale
    camera_right: vec4<f32>,   // xyz = camera right basis
    camera_up: vec4<f32>,      // xyz = camera up basis
};

@group(0) @binding(0)
var<uniform> u: FrameUniforms;

struct ParticleInstance {
    @location(0) world_pos: vec3<f32>,
    @location(1) size: f32,
    @location(2) axis_dir: vec3<f32>,   // normalized 3D exhaust axis
    @location(3) aspect: f32,           // half_len / size elongation ratio
    @location(4) heat: f32,             // layer sub-mode (0.0 primary body, 1.0 secondary sheath)
    @location(5) intensity: f32,        // brightness/opacity multiplier
    @location(6) kind: f32,             // 1.0 = throat core, 2.0 = fluid jet body, 3.0 = outer glow aura, 4.0 = mouth halo disc
    @location(7) spin: f32,             // per-instance flow phase offset
};

struct VertexOutput {
    @builtin(position) clip_pos: vec4<f32>,
    @location(0) uv: vec2<f32>,
    @location(1) heat: f32,
    @location(2) intensity: f32,
    @location(3) kind: f32,
    @location(4) seed: f32,
};

@vertex
fn vs_main(
    @builtin(vertex_index) vid: u32,
    inst: ParticleInstance,
) -> VertexOutput {
    var out: VertexOutput;

    var corner = vec2<f32>(0.0, 0.0);
    switch vid {
        case 0u: { corner = vec2<f32>(-1.0, -1.0); }
        case 1u: { corner = vec2<f32>( 1.0, -1.0); }
        case 2u: { corner = vec2<f32>( 1.0,  1.0); }
        case 3u: { corner = vec2<f32>(-1.0, -1.0); }
        case 4u: { corner = vec2<f32>( 1.0,  1.0); }
        default: { corner = vec2<f32>(-1.0,  1.0); }
    }

    var world_offset: vec3<f32>;
    if inst.kind > 3.5 {
        // Layer 3 (kind = 4.0): Camera-facing spherical billboard disc across nozzle exit mouth
        world_offset =
            u.camera_right.xyz * (corner.x * inst.size) +
            u.camera_up.xyz * (corner.y * inst.size * inst.aspect);
    } else {
        // Layers 0, 1, 2, 4: Cylindrical axial-aligned billboards locked along 3D exhaust axis
        let axis = normalize(inst.axis_dir);
        let to_cam = normalize(u.camera_pos.xyz - inst.world_pos);
        var side = cross(axis, to_cam);
        let side_len = length(side);
        if side_len < 0.001 {
            side = u.camera_right.xyz;
        } else {
            side = side / side_len;
        }
        world_offset =
            side * (corner.x * inst.size) +
            axis * (corner.y * inst.size * inst.aspect);
    }

    let world_p = inst.world_pos + world_offset;
    out.clip_pos = u.view_proj * vec4<f32>(world_p, 1.0);
    out.uv = corner;
    out.heat = inst.heat;
    out.intensity = inst.intensity;
    out.kind = inst.kind;
    out.seed = inst.spin;
    return out;
}

// Exact Owner-Icon studio airbrushed rocket exhaust gradient (ZERO neon lemon-yellow, ZERO noisy effects!):
//   0.00..0.22 : incandescent warm white-cream  (1.00, 0.97, 0.86)
//   0.22..0.52 : rich luminous solar honey-gold (1.00, 0.62, 0.08)
//   0.52..0.82 : fiery glowing tangerine-orange (1.00, 0.30, 0.02)
//   0.82..1.00 : warm smoky copper-amber tail   (0.76, 0.15, 0.01)
fn rocket_plume_ramp(t_in: f32) -> vec3<f32> {
    let t = clamp(t_in, 0.0, 1.0);
    let c_white  = vec3<f32>(1.00, 0.97, 0.86);
    let c_gold   = vec3<f32>(1.00, 0.62, 0.08);
    let c_orange = vec3<f32>(1.00, 0.30, 0.02);
    let c_amber  = vec3<f32>(0.76, 0.15, 0.01);

    if t < 0.22 {
        return mix(c_white, c_gold, smoothstep(0.0, 0.22, t));
    } else if t < 0.52 {
        return mix(c_gold, c_orange, smoothstep(0.22, 0.52, t));
    } else if t < 0.82 {
        return mix(c_orange, c_amber, smoothstep(0.52, 0.82, t));
    } else {
        return mix(c_amber, c_amber * 0.45, smoothstep(0.82, 1.0, t));
    }
}

@fragment
fn fs_main(in: VertexOutput) -> @location(0) vec4<f32> {
    if in.intensity <= 0.001 {
        discard;
    }

    // Ultra-calm organic studio breath (zero jittery noise streaks or particle artifacts!)
    let time = u.emitter_l.w;
    let breath = 0.985 + 0.015 * sin(time * 7.5 + in.seed);

    // CRITICAL: Output valid premultiplied RGBA (`rgb = color * a`, `0 <= rgb <= a`)
    // so Android Bitmap, Compose Skiko Desktop, and PNG composites all preserve the full blazing orange glow!

    // =========================================================================
    // LAYER 3 (kind == 4.0): Blazing Circular Incandescent Nozzle Aperture Disc
    // =========================================================================
    if in.kind > 3.5 {
        let r2 = dot(in.uv, in.uv);
        if r2 >= 1.0 {
            discard;
        }
        let r = sqrt(r2);
        let core_disc = exp(-r2 * 3.4) * smoothstep(1.0, 0.16, r);
        let warm_halo = exp(-r2 * 1.45) * smoothstep(1.0, 0.0, r);
        let mask = clamp((core_disc * 0.95 + warm_halo * 0.55) * in.intensity * breath, 0.0, 1.0);
        if mask <= 0.002 {
            discard;
        }
        let col = mix(vec3<f32>(1.00, 0.98, 0.90), vec3<f32>(1.00, 0.42, 0.03), smoothstep(0.18, 0.82, r));
        let a = clamp(mask * 0.92, 0.0, 0.96);
        return vec4<f32>(col * a, a);
    }

    // =========================================================================
    // LAYER 2 (kind == 3.0): Lush Airbrushed Fiery-Orange Outer Glow Aura
    // =========================================================================
    if in.kind > 2.5 {
        let along = clamp(in.uv.y * 0.5 + 0.5, 0.0, 1.0);
        let half_w = mix(0.95, 0.48, pow(along, 0.78));
        let rx = abs(in.uv.x) / max(half_w, 0.05);
        if rx >= 1.0 {
            discard;
        }
        let radial = exp(-rx * rx * 2.35) * smoothstep(1.0, 0.04, rx);
        let throat_in = smoothstep(0.0, 0.07, along);
        let tail_out = pow(max(1.0 - along, 0.0), 1.35);
        let mask = radial * throat_in * tail_out * in.intensity * breath;
        if mask <= 0.002 {
            discard;
        }

        let bloom_col = mix(
            vec3<f32>(1.00, 0.44, 0.04),
            vec3<f32>(0.96, 0.24, 0.015),
            smoothstep(0.06, 0.84, along + rx * 0.18),
        );
        let a = clamp(mask * 0.66, 0.0, 0.70);
        return vec4<f32>(bloom_col * a, a);
    }

    // =========================================================================
    // LAYERS 1 & 4 (kind == 2.0): Smooth Airbrushed Reference Plume Body & Long Tapered Tail
    // =========================================================================
    if in.kind > 1.5 {
        let along = clamp(in.uv.y * 0.5 + 0.5, 0.0, 1.0);
        let is_secondary = in.heat > 0.5;

        // Clean sculpted teardrop/spindle silhouette matching Owner Icon reference (ZERO noise distortion!)
        let shoulder = 1.0 + 0.10 * sin(clamp(along * 3.4, 0.0, 3.14159)) * smoothstep(0.02, 0.18, along);
        let taper = mix(select(0.84, 0.92, is_secondary), select(0.20, 0.34, is_secondary), pow(along, 0.86));
        let half_w = taper * shoulder;
        let rx = abs(in.uv.x) / max(half_w, 0.02);
        if rx >= 1.0 {
            discard;
        }

        let throat_in = smoothstep(0.0, 0.025, along);
        let tail_fade = pow(max(1.0 - along, 0.0), select(1.18, 1.42, is_secondary));

        // Silky airbrushed Gaussian cross-section (zero sharp edges, zero noisy stripes!)
        let radial = exp(-rx * rx * select(2.05, 2.65, is_secondary)) * smoothstep(1.0, 0.05, rx);
        let hot_spine = exp(-rx * rx * 4.5) * pow(max(1.0 - along, 0.0), 1.30);

        let temp_t = clamp(
            along * select(0.76, 0.90, is_secondary) + rx * rx * 0.44 - hot_spine * 0.24,
            0.0,
            1.0,
        );
        let col = rocket_plume_ramp(temp_t);

        let mask = clamp((radial + hot_spine * select(0.32, 0.12, is_secondary)) * throat_in * tail_fade * in.intensity * breath, 0.0, 1.0);
        if mask <= 0.002 {
            discard;
        }

        let a = clamp(mask * select(0.86, 0.52, is_secondary), 0.0, select(0.92, 0.58, is_secondary));
        return vec4<f32>(col * a, a);
    }

    // =========================================================================
    // LAYER 0 (kind == 1.0): Smooth Incandescent White-Gold Inner Core Spindle
    // =========================================================================
    let along = clamp(in.uv.y * 0.5 + 0.5, 0.0, 1.0);
    let half_w = mix(0.88, 0.16, pow(along, 0.95));
    let rx = abs(in.uv.x) / max(half_w, 0.02);
    if rx >= 1.0 {
        discard;
    }

    let radial = exp(-rx * rx * 2.15) * smoothstep(1.0, 0.06, rx);
    let throat_in = smoothstep(0.0, 0.020, along);
    let core_out = pow(max(1.0 - along, 0.0), 1.25);

    let mask = clamp(radial * throat_in * core_out * in.intensity * breath, 0.0, 1.0);
    if mask <= 0.002 {
        discard;
    }

    let c_throat = vec3<f32>(1.00, 0.99, 0.92);
    let c_gold = vec3<f32>(1.00, 0.62, 0.08);
    let core_t = clamp(along * 0.85 + rx * rx * 0.36, 0.0, 1.0);
    let col = mix(c_throat, c_gold, smoothstep(0.14, 0.86, core_t));

    let a = clamp(mask * 0.94, 0.0, 0.98);
    return vec4<f32>(col * a, a);
}
