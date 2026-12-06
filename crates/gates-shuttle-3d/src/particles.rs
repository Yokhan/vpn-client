use bytemuck::{Pod, Zeroable};
use glam::Vec3;

pub const LAYERS_PER_NOZZLE: usize = 5;
pub const TOTAL_VOLUMETRIC_LAYERS: usize = LAYERS_PER_NOZZLE * 2;
pub const MAX_GPU_INSTANCES: usize = TOTAL_VOLUMETRIC_LAYERS;

#[repr(C)]
#[derive(Copy, Clone, Debug, Pod, Zeroable)]
pub struct ParticleInstance {
    pub world_pos: [f32; 3],
    pub size: f32,
    pub axis_dir: [f32; 3],
    pub aspect: f32,
    pub heat: f32,
    pub intensity: f32,
    pub kind: f32, // 1.0 = throat core, 2.0 = fluid jet body/sheath, 3.0 = outer glow aura, 4.0 = nozzle mouth halo disc
    pub spin: f32, // per-instance phase offset for smooth continuous laminar flow
}

impl ParticleInstance {
    pub const ATTRIBS: [wgpu::VertexAttribute; 8] = wgpu::vertex_attr_array![
        0 => Float32x3,
        1 => Float32,
        2 => Float32x3,
        3 => Float32,
        4 => Float32,
        5 => Float32,
        6 => Float32,
        7 => Float32,
    ];

    pub fn desc() -> wgpu::VertexBufferLayout<'static> {
        wgpu::VertexBufferLayout {
            array_stride: std::mem::size_of::<ParticleInstance>() as wgpu::BufferAddress,
            step_mode: wgpu::VertexStepMode::Instance,
            attributes: &Self::ATTRIBS,
        }
    }
}

pub struct FireThrustSystem {
    elapsed_time: f32,
    gpu_instances: Vec<ParticleInstance>,
}

impl FireThrustSystem {
    pub fn new() -> Self {
        Self {
            elapsed_time: 0.0,
            gpu_instances: Vec::with_capacity(MAX_GPU_INSTANCES),
        }
    }

    pub fn elapsed_time(&self) -> f32 {
        self.elapsed_time
    }

    pub fn clear(&mut self) {
        self.gpu_instances.clear();
    }

    pub fn active_particle_count(&self) -> usize {
        self.gpu_instances.len()
    }

    /// Updates time and builds the 5-layer-per-nozzle (10 total) cohesive silky-fluid
    /// volumetric rocket plume instance slice (zero confetti dot particles):
    /// - Layer 2 (`kind = 3.0`): Soft Feathery Outer Volumetric Glow Aura
    /// - Layer 1 (`kind = 2.0`): Primary Fluid Supersonic Jet Body
    /// - Layer 4 (`kind = 2.0`, phase +3.7): Secondary Laminar Flow Sheath
    /// - Layer 3 (`kind = 4.0`): Nozzle Mouth Circular Halo Disc
    /// - Layer 0 (`kind = 1.0`): Full-Throat Incandescent White-Yellow Core
    pub fn update_and_build(
        &mut self,
        emitter_l: Vec3,
        dir_l: Vec3,
        emitter_r: Vec3,
        dir_r: Vec3,
        thrust: f32,
        dt_sec: f32,
    ) -> &[ParticleInstance] {
        let thrust = thrust.clamp(0.0, 1.0);
        let dt = if dt_sec.is_finite() {
            dt_sec.clamp(0.0, 0.05)
        } else {
            0.0
        };

        if thrust <= 0.001 && dt == 0.0 {
            self.clear();
            return &self.gpu_instances;
        }

        if dt > 0.0 {
            self.elapsed_time += dt;
        }

        self.gpu_instances.clear();
        if thrust <= 0.001 {
            return &self.gpu_instances;
        }

        // Draw outer-to-inner across both nozzles so soft glow aura wraps cleanly behind
        // the solid fluid jet bodies and blazing white-yellow nozzle throat cores.
        self.push_outer_aura(emitter_l, dir_l, thrust, 0.0);
        self.push_outer_aura(emitter_r, dir_r, thrust, 2.15);

        self.push_fluid_jet_body(emitter_l, dir_l, thrust, 0.0, false);
        self.push_fluid_jet_body(emitter_r, dir_r, thrust, 2.15, false);

        self.push_fluid_jet_body(emitter_l, dir_l, thrust, 3.7, true);
        self.push_fluid_jet_body(emitter_r, dir_r, thrust, 2.15 + 3.7, true);

        self.push_mouth_halo(emitter_l, dir_l, thrust, 0.0);
        self.push_mouth_halo(emitter_r, dir_r, thrust, 2.15);

        self.push_throat_core(emitter_l, dir_l, thrust, 0.0);
        self.push_throat_core(emitter_r, dir_r, thrust, 2.15);

        &self.gpu_instances
    }

    #[inline]
    fn plume_length(thrust: f32) -> f32 {
        // Long, lush cinematic afterburner plumes matching Owner Icon reference
        0.28 + 0.80 * thrust.powf(0.75)
    }

    #[inline]
    fn thrust_width_scale(thrust: f32) -> f32 {
        0.80 + 0.20 * thrust.powf(0.60)
    }

    #[inline]
    fn gentle_flutter(&self, phase: f32) -> f32 {
        let t = self.elapsed_time;
        // Ultra-calm subtle studio breathing (±1.6%, ZERO jittery particle/strobe effects!)
        0.984 + 0.016 * (t * 9.5 + phase).sin()
    }

    /// Layer 2 (`kind = 3.0`): Lush Soft Airbrushed Orange Glow Aura matching Owner Icon reference
    fn push_outer_aura(&mut self, origin: Vec3, exhaust_dir: Vec3, thrust: f32, phase: f32) {
        let dir = exhaust_dir.normalize_or(Vec3::NEG_Y);
        let flutter = self.gentle_flutter(phase);
        let plume_len = Self::plume_length(thrust) * (0.99 + 0.01 * flutter);
        let width_scale = Self::thrust_width_scale(thrust);

        let size = 0.255 * width_scale;
        let half_len = (1.38 * plume_len) * 0.5;
        let aspect = half_len / size.max(0.001);
        let center = (origin + dir * 0.008) + dir * half_len;

        self.gpu_instances.push(ParticleInstance {
            world_pos: center.to_array(),
            size,
            axis_dir: dir.to_array(),
            aspect,
            heat: 0.0,
            intensity: 0.92 * thrust.powf(0.72) * flutter,
            kind: 3.0,
            spin: phase,
        });
    }

    /// Layer 1 (`secondary = false`) & Layer 4 (`secondary = true`):
    /// Full-Bore Airbrushed Reference Plume Body & Long Luminous Orange-Amber Tail (`kind = 2.0`).
    fn push_fluid_jet_body(
        &mut self,
        origin: Vec3,
        exhaust_dir: Vec3,
        thrust: f32,
        phase: f32,
        secondary: bool,
    ) {
        let dir = exhaust_dir.normalize_or(Vec3::NEG_Y);
        let flutter = self.gentle_flutter(phase);
        let plume_len = Self::plume_length(thrust) * (0.99 + 0.01 * flutter);
        let width_scale = Self::thrust_width_scale(thrust);

        let size = if secondary { 0.168 } else { 0.142 } * width_scale;
        let len_mul = if secondary { 1.18 } else { 0.96 };
        let half_len = (len_mul * plume_len) * 0.5;
        let aspect = half_len / size.max(0.001);
        let start_inset = 0.006;
        let center = (origin - dir * start_inset) + dir * half_len;
        let base_intensity = if secondary { 0.86 } else { 1.24 };

        self.gpu_instances.push(ParticleInstance {
            world_pos: center.to_array(),
            size,
            axis_dir: dir.to_array(),
            aspect,
            heat: if secondary { 1.0 } else { 0.0 },
            intensity: base_intensity * thrust.powf(0.70) * flutter,
            kind: 2.0,
            spin: phase,
        });
    }

    /// Layer 3 (`kind = 4.0`): Blazing Full-Aperture Circular Nozzle Throat Glow Disc
    fn push_mouth_halo(&mut self, origin: Vec3, exhaust_dir: Vec3, thrust: f32, phase: f32) {
        let dir = exhaust_dir.normalize_or(Vec3::NEG_Y);
        let flutter = self.gentle_flutter(phase + 0.9);
        let width_scale = Self::thrust_width_scale(thrust);

        let size = 0.126 * width_scale;
        let center = origin + dir * 0.008;

        self.gpu_instances.push(ParticleInstance {
            world_pos: center.to_array(),
            size,
            axis_dir: dir.to_array(),
            aspect: 1.0,
            heat: 0.0,
            intensity: 1.28 * thrust.powf(0.68) * flutter,
            kind: 4.0,
            spin: phase,
        });
    }

    /// Layer 0 (`kind = 1.0`): Smooth Incandescent White-Gold Inner Core Spindle (ZERO shock-diamond noise!)
    fn push_throat_core(&mut self, origin: Vec3, exhaust_dir: Vec3, thrust: f32, phase: f32) {
        let dir = exhaust_dir.normalize_or(Vec3::NEG_Y);
        let flutter = self.gentle_flutter(phase + 1.4);
        let plume_len = Self::plume_length(thrust) * (0.992 + 0.008 * flutter);
        let width_scale = Self::thrust_width_scale(thrust);

        let size = 0.106 * width_scale;
        let half_len = (0.54 * plume_len) * 0.5;
        let aspect = half_len / size.max(0.001);
        let center = (origin - dir * 0.006) + dir * half_len;

        self.gpu_instances.push(ParticleInstance {
            world_pos: center.to_array(),
            size,
            axis_dir: dir.to_array(),
            aspect,
            heat: 0.0,
            intensity: 1.32 * thrust.powf(0.66) * flutter,
            kind: 1.0,
            spin: phase,
        });
    }
}

impl Default for FireThrustSystem {
    fn default() -> Self {
        Self::new()
    }
}
