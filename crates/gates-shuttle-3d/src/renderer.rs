use std::sync::mpsc;

use bytemuck::{Pod, Zeroable};
use glam::{EulerRot, Mat4, Quat, Vec3};
use wgpu::util::DeviceExt;

use crate::ibl::StudioIblGpu;
use crate::model::{RgbaImageData, ShuttleModel, ShuttleVertex};
use crate::particles::{FireThrustSystem, ParticleInstance, MAX_GPU_INSTANCES};

const COLOR_FORMAT: wgpu::TextureFormat = wgpu::TextureFormat::Rgba8Unorm;
const DEPTH_FORMAT: wgpu::TextureFormat = wgpu::TextureFormat::Depth32Float;
const SHADOW_MAP_SIZE: u32 = 1024;
const MAX_DIMENSION: u32 = 4096;

#[repr(C)]
#[derive(Copy, Clone, Debug, Pod, Zeroable)]
struct FrameUniforms {
    view_proj: [[f32; 4]; 4],
    model: [[f32; 4]; 4],
    normal_mat: [[f32; 4]; 4],
    light_view_proj: [[f32; 4]; 4],
    camera_pos: [f32; 4],   // xyz = camera world pos, w = thrust
    emitter_l: [f32; 4],    // xyz = world-space left nozzle emitter, w = time_sec
    emitter_r: [f32; 4],    // xyz = world-space right nozzle emitter, w = has_normal_tex (1.0/0.0)
    camera_right: [f32; 4], // xyz = camera right basis, w = has_ao_tex (1.0/0.0)
    camera_up: [f32; 4],    // xyz = camera up basis, w = normal_scale
}

#[derive(Copy, Clone, Debug)]
pub struct RenderParams {
    pub yaw_deg: f32,
    pub pitch_deg: f32,
    pub roll_deg: f32,
    pub thrust: f32,
    pub dt_sec: f32,
    pub zoom: f32,
}

impl Default for RenderParams {
    fn default() -> Self {
        Self {
            yaw_deg: 0.0,
            pitch_deg: 0.0,
            roll_deg: 0.0,
            thrust: 0.0,
            dt_sec: 0.0,
            zoom: 1.0,
        }
    }
}

#[derive(Debug)]
pub enum RendererError {
    InvalidDimensions(u32, u32),
    NoAdapter,
    DeviceRequest(String),
    BufferMap(String),
}

impl std::fmt::Display for RendererError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            RendererError::InvalidDimensions(w, h) => {
                write!(f, "Invalid render target dimensions: {w}x{h}")
            }
            RendererError::NoAdapter => write!(f, "No compatible wgpu GPU/fallback adapter found"),
            RendererError::DeviceRequest(e) => write!(f, "Failed to request wgpu device: {e}"),
            RendererError::BufferMap(e) => write!(f, "Failed to map GPU staging buffer: {e}"),
        }
    }
}

impl std::error::Error for RendererError {}

struct RenderTargets {
    width: u32,
    height: u32,
    padded_bytes_per_row: u32,
    msaa_color_view: Option<wgpu::TextureView>,
    resolve_color_texture: wgpu::Texture,
    resolve_color_view: wgpu::TextureView,
    depth_view: wgpu::TextureView,
    staging_buffer: wgpu::Buffer,
}

pub struct ShuttleRenderer {
    adapter_name: String,
    adapter_backend: String,
    sample_count: u32,
    device: wgpu::Device,
    queue: wgpu::Queue,
    shadow_pipeline: wgpu::RenderPipeline,
    shadow_depth_view: wgpu::TextureView,
    pbr_pipeline: wgpu::RenderPipeline,
    particle_pipeline: wgpu::RenderPipeline,
    uniform_buffer: wgpu::Buffer,
    uniform_bind_group: wgpu::BindGroup,
    texture_bind_group: wgpu::BindGroup,
    studio_ibl: StudioIblGpu,
    vertex_buffer: wgpu::Buffer,
    index_buffer: wgpu::Buffer,
    index_count: u32,
    particle_buffer: wgpu::Buffer,
    targets: RenderTargets,
    model_emitter_l: Vec3,
    model_emitter_r: Vec3,
    model_exhaust_dir_l: Vec3,
    model_exhaust_dir_r: Vec3,
    has_normal_tex: bool,
    has_ao_tex: bool,
    normal_scale: f32,
    particles: FireThrustSystem,
    reusable_argb: Vec<i32>,
}

impl ShuttleRenderer {
    pub fn new(model: &ShuttleModel, width: u32, height: u32) -> Result<Self, RendererError> {
        validate_dimensions(width, height)?;

        let backends = select_backends();
        let instance = wgpu::Instance::new(&wgpu::InstanceDescriptor {
            backends,
            ..Default::default()
        });

        let adapter = request_best_adapter(&instance).ok_or(RendererError::NoAdapter)?;
        let info = adapter.get_info();
        let adapter_name = info.name.clone();
        let adapter_backend = format!("{:?}", info.backend);

        // Prefer 4x MSAA; gracefully fall back to 1x on minimal/software adapters that lack 4x.
        let color_flags = adapter.get_texture_format_features(COLOR_FORMAT).flags;
        let depth_flags = adapter.get_texture_format_features(DEPTH_FORMAT).flags;
        let sample_count =
            if color_flags.sample_count_supported(4) && depth_flags.sample_count_supported(4) {
                4
            } else {
                1
            };

        let required_limits = wgpu::Limits::downlevel_defaults().using_resolution(adapter.limits());
        let (device, queue) = pollster::block_on(adapter.request_device(
            &wgpu::DeviceDescriptor {
                label: Some("gates_shuttle_3d_device"),
                required_features: wgpu::Features::empty(),
                required_limits,
                memory_hints: wgpu::MemoryHints::Performance,
            },
            None,
        ))
        .map_err(|e| RendererError::DeviceRequest(e.to_string()))?;

        let uniform_buffer = device.create_buffer(&wgpu::BufferDescriptor {
            label: Some("shuttle_frame_uniforms"),
            size: std::mem::size_of::<FrameUniforms>() as u64,
            usage: wgpu::BufferUsages::UNIFORM | wgpu::BufferUsages::COPY_DST,
            mapped_at_creation: false,
        });

        let uniform_bgl = device.create_bind_group_layout(&wgpu::BindGroupLayoutDescriptor {
            label: Some("shuttle_uniform_bgl"),
            entries: &[wgpu::BindGroupLayoutEntry {
                binding: 0,
                visibility: wgpu::ShaderStages::VERTEX_FRAGMENT,
                ty: wgpu::BindingType::Buffer {
                    ty: wgpu::BufferBindingType::Uniform,
                    has_dynamic_offset: false,
                    min_binding_size: None,
                },
                count: None,
            }],
        });

        let uniform_bind_group = device.create_bind_group(&wgpu::BindGroupDescriptor {
            label: Some("shuttle_uniform_bg"),
            layout: &uniform_bgl,
            entries: &[wgpu::BindGroupEntry {
                binding: 0,
                resource: uniform_buffer.as_entire_binding(),
            }],
        });

        // @group(1): Baked glTF 2.0 PBR textures (BaseColor sRGB, Tangent Normal, ORM) + linear sampler
        let max_tex_dim = device.limits().max_texture_dimension_2d.max(1);

        let neutral_white = RgbaImageData {
            width: 1,
            height: 1,
            pixels: vec![255, 255, 255, 255],
        };
        let neutral_normal = RgbaImageData {
            width: 1,
            height: 1,
            pixels: vec![128, 128, 255, 255],
        };

        let base_color_view = upload_pbr_texture(
            &device,
            &queue,
            "shuttle_base_color_tex",
            model.base_color_tex.as_ref().unwrap_or(&neutral_white),
            TextureKind::BaseColorSrgb,
            max_tex_dim,
        );
        let normal_view = upload_pbr_texture(
            &device,
            &queue,
            "shuttle_normal_tex",
            model.normal_tex.as_ref().unwrap_or(&neutral_normal),
            TextureKind::TangentNormal,
            max_tex_dim,
        );
        let orm_view = upload_pbr_texture(
            &device,
            &queue,
            "shuttle_orm_tex",
            model.orm_tex.as_ref().unwrap_or(&neutral_white),
            TextureKind::LinearOrm,
            max_tex_dim,
        );

        let tex_sampler = device.create_sampler(&wgpu::SamplerDescriptor {
            label: Some("shuttle_pbr_tex_sampler"),
            address_mode_u: wgpu::AddressMode::ClampToEdge,
            address_mode_v: wgpu::AddressMode::ClampToEdge,
            address_mode_w: wgpu::AddressMode::ClampToEdge,
            mag_filter: wgpu::FilterMode::Linear,
            min_filter: wgpu::FilterMode::Linear,
            mipmap_filter: wgpu::FilterMode::Linear,
            ..Default::default()
        });

        // 1024x1024 PCF Directional Key-Light Shadow Map (real soft 3D self-shadows from spine, nacelles & cowls!)
        let shadow_tex = device.create_texture(&wgpu::TextureDescriptor {
            label: Some("shuttle_shadow_map"),
            size: wgpu::Extent3d {
                width: SHADOW_MAP_SIZE,
                height: SHADOW_MAP_SIZE,
                depth_or_array_layers: 1,
            },
            mip_level_count: 1,
            sample_count: 1,
            dimension: wgpu::TextureDimension::D2,
            format: DEPTH_FORMAT,
            usage: wgpu::TextureUsages::RENDER_ATTACHMENT | wgpu::TextureUsages::TEXTURE_BINDING,
            view_formats: &[],
        });
        let shadow_depth_view = shadow_tex.create_view(&wgpu::TextureViewDescriptor::default());
        let shadow_sampler = device.create_sampler(&wgpu::SamplerDescriptor {
            label: Some("shuttle_shadow_pcf_sampler"),
            address_mode_u: wgpu::AddressMode::ClampToEdge,
            address_mode_v: wgpu::AddressMode::ClampToEdge,
            address_mode_w: wgpu::AddressMode::ClampToEdge,
            mag_filter: wgpu::FilterMode::Linear,
            min_filter: wgpu::FilterMode::Linear,
            compare: Some(wgpu::CompareFunction::LessEqual),
            ..Default::default()
        });

        let texture_bgl = device.create_bind_group_layout(&wgpu::BindGroupLayoutDescriptor {
            label: Some("shuttle_pbr_texture_bgl"),
            entries: &[
                wgpu::BindGroupLayoutEntry {
                    binding: 0,
                    visibility: wgpu::ShaderStages::FRAGMENT,
                    ty: wgpu::BindingType::Texture {
                        sample_type: wgpu::TextureSampleType::Float { filterable: true },
                        view_dimension: wgpu::TextureViewDimension::D2,
                        multisampled: false,
                    },
                    count: None,
                },
                wgpu::BindGroupLayoutEntry {
                    binding: 1,
                    visibility: wgpu::ShaderStages::FRAGMENT,
                    ty: wgpu::BindingType::Texture {
                        sample_type: wgpu::TextureSampleType::Float { filterable: true },
                        view_dimension: wgpu::TextureViewDimension::D2,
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
                wgpu::BindGroupLayoutEntry {
                    binding: 4,
                    visibility: wgpu::ShaderStages::FRAGMENT,
                    ty: wgpu::BindingType::Texture {
                        sample_type: wgpu::TextureSampleType::Depth,
                        view_dimension: wgpu::TextureViewDimension::D2,
                        multisampled: false,
                    },
                    count: None,
                },
                wgpu::BindGroupLayoutEntry {
                    binding: 5,
                    visibility: wgpu::ShaderStages::FRAGMENT,
                    ty: wgpu::BindingType::Sampler(wgpu::SamplerBindingType::Comparison),
                    count: None,
                },
            ],
        });

        let texture_bind_group = device.create_bind_group(&wgpu::BindGroupDescriptor {
            label: Some("shuttle_pbr_texture_bg"),
            layout: &texture_bgl,
            entries: &[
                wgpu::BindGroupEntry {
                    binding: 0,
                    resource: wgpu::BindingResource::TextureView(&base_color_view),
                },
                wgpu::BindGroupEntry {
                    binding: 1,
                    resource: wgpu::BindingResource::TextureView(&normal_view),
                },
                wgpu::BindGroupEntry {
                    binding: 2,
                    resource: wgpu::BindingResource::TextureView(&orm_view),
                },
                wgpu::BindGroupEntry {
                    binding: 3,
                    resource: wgpu::BindingResource::Sampler(&tex_sampler),
                },
                wgpu::BindGroupEntry {
                    binding: 4,
                    resource: wgpu::BindingResource::TextureView(&shadow_depth_view),
                },
                wgpu::BindGroupEntry {
                    binding: 5,
                    resource: wgpu::BindingResource::Sampler(&shadow_sampler),
                },
            ],
        });

        // @group(2): Real prefiltered Studio IBL cubemap (PMREM) + Diffuse Irradiance cubemap + Split-Sum DFG LUT
        let studio_ibl = StudioIblGpu::new_for_adapter(&adapter, &device, &queue);

        let shadow_pipeline_layout =
            device.create_pipeline_layout(&wgpu::PipelineLayoutDescriptor {
                label: Some("shuttle_shadow_pipeline_layout"),
                bind_group_layouts: &[&uniform_bgl],
                push_constant_ranges: &[],
            });

        let pbr_pipeline_layout = device.create_pipeline_layout(&wgpu::PipelineLayoutDescriptor {
            label: Some("shuttle_pbr_pipeline_layout"),
            bind_group_layouts: &[&uniform_bgl, &texture_bgl, studio_ibl.bind_group_layout()],
            push_constant_ranges: &[],
        });

        let particle_pipeline_layout =
            device.create_pipeline_layout(&wgpu::PipelineLayoutDescriptor {
                label: Some("shuttle_particle_pipeline_layout"),
                bind_group_layouts: &[&uniform_bgl],
                push_constant_ranges: &[],
            });

        // 0. Depth-Only PCF Shadow Map Pipeline
        let pbr_shader = device.create_shader_module(wgpu::ShaderModuleDescriptor {
            label: Some("shuttle_pbr_shader"),
            source: wgpu::ShaderSource::Wgsl(include_str!("shaders/shuttle_pbr.wgsl").into()),
        });

        let shadow_pipeline = device.create_render_pipeline(&wgpu::RenderPipelineDescriptor {
            label: Some("shuttle_shadow_pipeline"),
            layout: Some(&shadow_pipeline_layout),
            vertex: wgpu::VertexState {
                module: &pbr_shader,
                entry_point: Some("vs_shadow"),
                buffers: &[ShuttleVertex::desc()],
                compilation_options: wgpu::PipelineCompilationOptions::default(),
            },
            fragment: None,
            primitive: wgpu::PrimitiveState {
                topology: wgpu::PrimitiveTopology::TriangleList,
                strip_index_format: None,
                front_face: wgpu::FrontFace::Ccw,
                cull_mode: None,
                polygon_mode: wgpu::PolygonMode::Fill,
                unclipped_depth: false,
                conservative: false,
            },
            depth_stencil: Some(wgpu::DepthStencilState {
                format: DEPTH_FORMAT,
                depth_write_enabled: true,
                depth_compare: wgpu::CompareFunction::LessEqual,
                stencil: wgpu::StencilState::default(),
                bias: wgpu::DepthBiasState {
                    constant: 2,
                    slope_scale: 2.0,
                    clamp: 0.0,
                },
            }),
            multisample: wgpu::MultisampleState::default(),
            multiview: None,
            cache: None,
        });

        let pbr_pipeline = device.create_render_pipeline(&wgpu::RenderPipelineDescriptor {
            label: Some("shuttle_pbr_pipeline"),
            layout: Some(&pbr_pipeline_layout),
            vertex: wgpu::VertexState {
                module: &pbr_shader,
                entry_point: Some("vs_main"),
                buffers: &[ShuttleVertex::desc()],
                compilation_options: wgpu::PipelineCompilationOptions::default(),
            },
            fragment: Some(wgpu::FragmentState {
                module: &pbr_shader,
                entry_point: Some("fs_main"),
                targets: &[Some(wgpu::ColorTargetState {
                    format: COLOR_FORMAT,
                    blend: Some(wgpu::BlendState::PREMULTIPLIED_ALPHA_BLENDING),
                    write_mask: wgpu::ColorWrites::ALL,
                })],
                compilation_options: wgpu::PipelineCompilationOptions::default(),
            }),
            primitive: wgpu::PrimitiveState {
                topology: wgpu::PrimitiveTopology::TriangleList,
                strip_index_format: None,
                front_face: wgpu::FrontFace::Ccw,
                cull_mode: None, // Double-sided with front_facing normal flip protects thin CAD shells/nozzles
                polygon_mode: wgpu::PolygonMode::Fill,
                unclipped_depth: false,
                conservative: false,
            },
            depth_stencil: Some(wgpu::DepthStencilState {
                format: DEPTH_FORMAT,
                depth_write_enabled: true,
                depth_compare: wgpu::CompareFunction::Less,
                stencil: wgpu::StencilState::default(),
                bias: wgpu::DepthBiasState::default(),
            }),
            multisample: wgpu::MultisampleState {
                count: sample_count,
                mask: !0,
                alpha_to_coverage_enabled: false,
            },
            multiview: None,
            cache: None,
        });

        // 2. GPU FireThrust particle & Mach-diamond plasma core pipeline
        let particle_shader = device.create_shader_module(wgpu::ShaderModuleDescriptor {
            label: Some("fire_thrust_shader"),
            source: wgpu::ShaderSource::Wgsl(include_str!("shaders/fire_thrust.wgsl").into()),
        });

        let particle_blend = wgpu::BlendState {
            color: wgpu::BlendComponent {
                src_factor: wgpu::BlendFactor::One,
                dst_factor: wgpu::BlendFactor::OneMinusSrcAlpha,
                operation: wgpu::BlendOperation::Add,
            },
            alpha: wgpu::BlendComponent {
                src_factor: wgpu::BlendFactor::One,
                dst_factor: wgpu::BlendFactor::OneMinusSrcAlpha,
                operation: wgpu::BlendOperation::Add,
            },
        };

        let particle_pipeline = device.create_render_pipeline(&wgpu::RenderPipelineDescriptor {
            label: Some("fire_thrust_pipeline"),
            layout: Some(&particle_pipeline_layout),
            vertex: wgpu::VertexState {
                module: &particle_shader,
                entry_point: Some("vs_main"),
                buffers: &[ParticleInstance::desc()],
                compilation_options: wgpu::PipelineCompilationOptions::default(),
            },
            fragment: Some(wgpu::FragmentState {
                module: &particle_shader,
                entry_point: Some("fs_main"),
                targets: &[Some(wgpu::ColorTargetState {
                    format: COLOR_FORMAT,
                    blend: Some(particle_blend),
                    write_mask: wgpu::ColorWrites::ALL,
                })],
                compilation_options: wgpu::PipelineCompilationOptions::default(),
            }),
            primitive: wgpu::PrimitiveState {
                topology: wgpu::PrimitiveTopology::TriangleList,
                strip_index_format: None,
                front_face: wgpu::FrontFace::Ccw,
                cull_mode: None,
                polygon_mode: wgpu::PolygonMode::Fill,
                unclipped_depth: false,
                conservative: false,
            },
            depth_stencil: Some(wgpu::DepthStencilState {
                format: DEPTH_FORMAT,
                depth_write_enabled: false,
                depth_compare: wgpu::CompareFunction::Less,
                stencil: wgpu::StencilState::default(),
                bias: wgpu::DepthBiasState::default(),
            }),
            multisample: wgpu::MultisampleState {
                count: sample_count,
                mask: !0,
                alpha_to_coverage_enabled: false,
            },
            multiview: None,
            cache: None,
        });

        let vertex_buffer = device.create_buffer_init(&wgpu::util::BufferInitDescriptor {
            label: Some("shuttle_vertex_buffer"),
            contents: bytemuck::cast_slice(&model.vertices),
            usage: wgpu::BufferUsages::VERTEX,
        });

        let index_buffer = device.create_buffer_init(&wgpu::util::BufferInitDescriptor {
            label: Some("shuttle_index_buffer"),
            contents: bytemuck::cast_slice(&model.indices),
            usage: wgpu::BufferUsages::INDEX,
        });

        let particle_buffer = device.create_buffer(&wgpu::BufferDescriptor {
            label: Some("fire_thrust_instance_buffer"),
            size: (MAX_GPU_INSTANCES * std::mem::size_of::<ParticleInstance>()) as u64,
            usage: wgpu::BufferUsages::VERTEX | wgpu::BufferUsages::COPY_DST,
            mapped_at_creation: false,
        });

        let targets = create_render_targets(&device, width, height, sample_count);
        let pixel_count = (width as usize).saturating_mul(height as usize);

        Ok(Self {
            adapter_name,
            adapter_backend,
            sample_count,
            device,
            queue,
            shadow_pipeline,
            shadow_depth_view,
            pbr_pipeline,
            particle_pipeline,
            uniform_buffer,
            uniform_bind_group,
            texture_bind_group,
            studio_ibl,
            vertex_buffer,
            index_buffer,
            index_count: model.indices.len() as u32,
            particle_buffer,
            targets,
            model_emitter_l: model.emitter_l,
            model_emitter_r: model.emitter_r,
            model_exhaust_dir_l: model.exhaust_dir_l,
            model_exhaust_dir_r: model.exhaust_dir_r,
            has_normal_tex: model.has_normal_tex,
            has_ao_tex: model.has_ao_tex,
            normal_scale: model.normal_scale,
            particles: FireThrustSystem::new(),
            reusable_argb: vec![0; pixel_count],
        })
    }

    pub fn width(&self) -> u32 {
        self.targets.width
    }

    pub fn height(&self) -> u32 {
        self.targets.height
    }

    pub fn sample_count(&self) -> u32 {
        self.sample_count
    }

    pub fn adapter_name(&self) -> &str {
        &self.adapter_name
    }

    pub fn adapter_backend(&self) -> &str {
        &self.adapter_backend
    }

    pub fn resize(&mut self, width: u32, height: u32) -> Result<(), RendererError> {
        validate_dimensions(width, height)?;
        if self.targets.width == width && self.targets.height == height {
            return Ok(());
        }
        self.targets = create_render_targets(&self.device, width, height, self.sample_count);
        let pixel_count = (width as usize).saturating_mul(height as usize);
        self.reusable_argb.resize(pixel_count, 0);
        Ok(())
    }

    /// Renders a frame and returns a slice of tightly packed `0xAARRGGBB` (`i32` for JNI).
    pub fn render_argb(&mut self, params: RenderParams) -> Result<&[i32], RendererError> {
        self.execute_render_pass(params);

        let width = self.targets.width as usize;
        let height = self.targets.height as usize;
        let padded_stride = self.targets.padded_bytes_per_row as usize;

        let slice = self.targets.staging_buffer.slice(..);
        let (tx, rx) = mpsc::channel();
        slice.map_async(wgpu::MapMode::Read, move |res| {
            let _ = tx.send(res);
        });
        self.device.poll(wgpu::Maintain::Wait);
        rx.recv()
            .map_err(|e| RendererError::BufferMap(e.to_string()))?
            .map_err(|e| RendererError::BufferMap(format!("{e:?}")))?;

        {
            let data = slice.get_mapped_range();
            let out = &mut self.reusable_argb;
            for y in 0..height {
                let row = &data[y * padded_stride..y * padded_stride + width * 4];
                let dst_row = &mut out[y * width..(y + 1) * width];
                for x in 0..width {
                    let o = x * 4;
                    let r = row[o] as u32;
                    let g = row[o + 1] as u32;
                    let b = row[o + 2] as u32;
                    let a = row[o + 3] as u32;
                    let argb = (a << 24) | (r << 16) | (g << 8) | b;
                    dst_row[x] = argb as i32;
                }
            }
        }
        self.targets.staging_buffer.unmap();
        Ok(&self.reusable_argb)
    }

    /// Renders a frame and returns tightly packed premultiplied RGBA8 bytes (`width * height * 4`).
    pub fn render_rgba(&mut self, params: RenderParams) -> Result<Vec<u8>, RendererError> {
        self.execute_render_pass(params);

        let width = self.targets.width as usize;
        let height = self.targets.height as usize;
        let unpadded_stride = width * 4;
        let padded_stride = self.targets.padded_bytes_per_row as usize;

        let slice = self.targets.staging_buffer.slice(..);
        let (tx, rx) = mpsc::channel();
        slice.map_async(wgpu::MapMode::Read, move |res| {
            let _ = tx.send(res);
        });
        self.device.poll(wgpu::Maintain::Wait);
        rx.recv()
            .map_err(|e| RendererError::BufferMap(e.to_string()))?
            .map_err(|e| RendererError::BufferMap(format!("{e:?}")))?;

        let mut out = vec![0u8; unpadded_stride * height];
        {
            let data = slice.get_mapped_range();
            for y in 0..height {
                let src = &data[y * padded_stride..y * padded_stride + unpadded_stride];
                let dst = &mut out[y * unpadded_stride..(y + 1) * unpadded_stride];
                dst.copy_from_slice(src);
            }
        }
        self.targets.staging_buffer.unmap();
        Ok(out)
    }

    fn execute_render_pass(&mut self, params: RenderParams) {
        let yaw = sanitize_f32(params.yaw_deg, 0.0).to_radians();
        let pitch = sanitize_f32(params.pitch_deg, 0.0).to_radians();
        let roll = sanitize_f32(params.roll_deg, 0.0).to_radians();
        let thrust = sanitize_f32(params.thrust, 0.0).clamp(0.0, 1.0);
        let zoom = sanitize_f32(params.zoom, 1.0).clamp(0.25, 4.0);

        // Heroic upright 3D perspective camera:
        // Symmetrical straight-upward ascent with 42° FOV and clean slight below-aft vantage
        // revealing sculpted fuselage depth, dorsal crest, hollow glowing nozzles & fluid plumes.
        let target = Vec3::new(0.0, -0.18, 0.0);
        let base_eye = Vec3::new(0.0, -0.64, 2.72);
        let eye = target + (base_eye - target) / zoom;
        let up = Vec3::Y;

        let view = Mat4::look_at_rh(eye, target, up);
        let aspect = self.targets.width as f32 / self.targets.height as f32;
        let proj = Mat4::perspective_rh(42.0_f32.to_radians(), aspect, 0.1, 50.0);
        let view_proj = proj * view;

        // Camera world-space basis vectors for billboarded GPU particles
        let forward = (target - eye).normalize();
        let cam_right = forward.cross(up).normalize();
        let cam_up = cam_right.cross(forward).normalize();

        // Model rotation: yaw around Y (spine), pitch around X (nose tilt), roll around Z (bank)
        let rot = Quat::from_euler(EulerRot::YXZ, yaw, pitch, roll);
        let model = Mat4::from_quat(rot);
        let normal_mat = model.inverse().transpose();

        // Transform twin nozzle emitters & exhaust directions into world space
        let emitter_l_world = model.transform_point3(self.model_emitter_l);
        let emitter_r_world = model.transform_point3(self.model_emitter_r);
        let dir_l_world = model
            .transform_vector3(self.model_exhaust_dir_l)
            .normalize_or(Vec3::NEG_Y);
        let dir_r_world = model
            .transform_vector3(self.model_exhaust_dir_r)
            .normalize_or(Vec3::NEG_Y);

        // Update deterministic GPU particle pool + Mach-diamond core instances
        let instances = self.particles.update_and_build(
            emitter_l_world,
            dir_l_world,
            emitter_r_world,
            dir_r_world,
            thrust,
            params.dt_sec,
        );
        let instance_count = instances.len() as u32;
        if instance_count > 0 {
            self.queue
                .write_buffer(&self.particle_buffer, 0, bytemuck::cast_slice(instances));
        }

        // Sculpted Raking Left-Side Chiaroscuro Studio Key Shadow Camera (~19 deg grazing elevation!)
        // Casts crisp sculptural 3D shadows across dorsal valley & right nacelle while keeping right wing luminous!
        let light_eye = Vec3::new(-2.70, 0.55, 0.94);
        let light_view = Mat4::look_at_rh(light_eye, Vec3::ZERO, Vec3::Y);
        let light_proj = Mat4::orthographic_rh(-1.35, 1.35, -1.35, 1.35, 0.2, 6.0);
        let light_view_proj = light_proj * light_view;

        let uniforms = FrameUniforms {
            view_proj: view_proj.to_cols_array_2d(),
            model: model.to_cols_array_2d(),
            normal_mat: normal_mat.to_cols_array_2d(),
            light_view_proj: light_view_proj.to_cols_array_2d(),
            camera_pos: [eye.x, eye.y, eye.z, thrust],
            emitter_l: [
                emitter_l_world.x,
                emitter_l_world.y,
                emitter_l_world.z,
                self.particles.elapsed_time(),
            ],
            emitter_r: [
                emitter_r_world.x,
                emitter_r_world.y,
                emitter_r_world.z,
                if self.has_normal_tex { 1.0 } else { 0.0 },
            ],
            camera_right: [
                cam_right.x,
                cam_right.y,
                cam_right.z,
                if self.has_ao_tex { 1.0 } else { 0.0 },
            ],
            camera_up: [cam_up.x, cam_up.y, cam_up.z, self.normal_scale],
        };
        self.queue
            .write_buffer(&self.uniform_buffer, 0, bytemuck::bytes_of(&uniforms));

        let mut encoder = self
            .device
            .create_command_encoder(&wgpu::CommandEncoderDescriptor {
                label: Some("shuttle_render_encoder"),
            });

        // Pass 0: 1024x1024 Directional Key-Light Depth Shadow Map
        {
            let mut shadow_pass = encoder.begin_render_pass(&wgpu::RenderPassDescriptor {
                label: Some("shuttle_shadow_pass"),
                color_attachments: &[],
                depth_stencil_attachment: Some(wgpu::RenderPassDepthStencilAttachment {
                    view: &self.shadow_depth_view,
                    depth_ops: Some(wgpu::Operations {
                        load: wgpu::LoadOp::Clear(1.0),
                        store: wgpu::StoreOp::Store,
                    }),
                    stencil_ops: None,
                }),
                timestamp_writes: None,
                occlusion_query_set: None,
            });
            shadow_pass.set_pipeline(&self.shadow_pipeline);
            shadow_pass.set_bind_group(0, &self.uniform_bind_group, &[]);
            shadow_pass.set_vertex_buffer(0, self.vertex_buffer.slice(..));
            shadow_pass.set_index_buffer(self.index_buffer.slice(..), wgpu::IndexFormat::Uint32);
            shadow_pass.draw_indexed(0..self.index_count, 0, 0..1);
        }

        {
            let color_attachment = match &self.targets.msaa_color_view {
                Some(msaa_view) => wgpu::RenderPassColorAttachment {
                    view: msaa_view,
                    resolve_target: Some(&self.targets.resolve_color_view),
                    ops: wgpu::Operations {
                        load: wgpu::LoadOp::Clear(wgpu::Color::TRANSPARENT),
                        store: wgpu::StoreOp::Discard,
                    },
                },
                None => wgpu::RenderPassColorAttachment {
                    view: &self.targets.resolve_color_view,
                    resolve_target: None,
                    ops: wgpu::Operations {
                        load: wgpu::LoadOp::Clear(wgpu::Color::TRANSPARENT),
                        store: wgpu::StoreOp::Store,
                    },
                },
            };

            let mut pass = encoder.begin_render_pass(&wgpu::RenderPassDescriptor {
                label: Some("shuttle_msaa_pass"),
                color_attachments: &[Some(color_attachment)],
                depth_stencil_attachment: Some(wgpu::RenderPassDepthStencilAttachment {
                    view: &self.targets.depth_view,
                    depth_ops: Some(wgpu::Operations {
                        load: wgpu::LoadOp::Clear(1.0),
                        store: wgpu::StoreOp::Discard,
                    }),
                    stencil_ops: None,
                }),
                timestamp_writes: None,
                occlusion_query_set: None,
            });

            // Pass 1: Opaque PBR Shuttle Hull (writes Z-buffer)
            pass.set_pipeline(&self.pbr_pipeline);
            pass.set_bind_group(0, &self.uniform_bind_group, &[]);
            pass.set_bind_group(1, &self.texture_bind_group, &[]);
            pass.set_bind_group(2, self.studio_ibl.bind_group(), &[]);
            pass.set_vertex_buffer(0, self.vertex_buffer.slice(..));
            pass.set_index_buffer(self.index_buffer.slice(..), wgpu::IndexFormat::Uint32);
            pass.draw_indexed(0..self.index_count, 0, 0..1);

            // Pass 2: GPU FireThrust particles & Mach-diamond cores (tests Z-buffer, no depth write)
            if instance_count > 0 {
                pass.set_pipeline(&self.particle_pipeline);
                pass.set_bind_group(0, &self.uniform_bind_group, &[]);
                pass.set_vertex_buffer(0, self.particle_buffer.slice(..));
                pass.draw(0..6, 0..instance_count);
            }
        }

        // Copy single-sample resolved RGBA8 texture into MAP_READ staging buffer
        encoder.copy_texture_to_buffer(
            wgpu::TexelCopyTextureInfo {
                texture: &self.targets.resolve_color_texture,
                mip_level: 0,
                origin: wgpu::Origin3d::ZERO,
                aspect: wgpu::TextureAspect::All,
            },
            wgpu::TexelCopyBufferInfo {
                buffer: &self.targets.staging_buffer,
                layout: wgpu::TexelCopyBufferLayout {
                    offset: 0,
                    bytes_per_row: Some(self.targets.padded_bytes_per_row),
                    rows_per_image: Some(self.targets.height),
                },
            },
            wgpu::Extent3d {
                width: self.targets.width,
                height: self.targets.height,
                depth_or_array_layers: 1,
            },
        );

        self.queue.submit(std::iter::once(encoder.finish()));
    }
}

fn validate_dimensions(width: u32, height: u32) -> Result<(), RendererError> {
    if width == 0 || height == 0 || width > MAX_DIMENSION || height > MAX_DIMENSION {
        return Err(RendererError::InvalidDimensions(width, height));
    }
    Ok(())
}

fn sanitize_f32(v: f32, fallback: f32) -> f32 {
    if v.is_finite() {
        v
    } else {
        fallback
    }
}

fn select_backends() -> wgpu::Backends {
    #[cfg(target_os = "android")]
    {
        wgpu::Backends::VULKAN | wgpu::Backends::GL
    }
    #[cfg(not(target_os = "android"))]
    {
        wgpu::Backends::PRIMARY | wgpu::Backends::GL
    }
}

fn request_best_adapter(instance: &wgpu::Instance) -> Option<wgpu::Adapter> {
    let attempts = [
        (wgpu::PowerPreference::HighPerformance, false),
        (wgpu::PowerPreference::LowPower, false),
        (wgpu::PowerPreference::None, true),
    ];
    for (pref, fallback) in attempts {
        if let Some(adapter) = pollster::block_on(instance.request_adapter(
            &wgpu::RequestAdapterOptions {
                power_preference: pref,
                compatible_surface: None,
                force_fallback_adapter: fallback,
            },
        )) {
            return Some(adapter);
        }
    }
    None
}

fn create_render_targets(
    device: &wgpu::Device,
    width: u32,
    height: u32,
    sample_count: u32,
) -> RenderTargets {
    let size = wgpu::Extent3d {
        width,
        height,
        depth_or_array_layers: 1,
    };

    let msaa_color_view = if sample_count > 1 {
        let tex = device.create_texture(&wgpu::TextureDescriptor {
            label: Some("shuttle_msaa_color"),
            size,
            mip_level_count: 1,
            sample_count,
            dimension: wgpu::TextureDimension::D2,
            format: COLOR_FORMAT,
            usage: wgpu::TextureUsages::RENDER_ATTACHMENT,
            view_formats: &[],
        });
        Some(tex.create_view(&wgpu::TextureViewDescriptor::default()))
    } else {
        None
    };

    let resolve_color_texture = device.create_texture(&wgpu::TextureDescriptor {
        label: Some("shuttle_resolve_color"),
        size,
        mip_level_count: 1,
        sample_count: 1,
        dimension: wgpu::TextureDimension::D2,
        format: COLOR_FORMAT,
        usage: wgpu::TextureUsages::RENDER_ATTACHMENT | wgpu::TextureUsages::COPY_SRC,
        view_formats: &[],
    });
    let resolve_color_view =
        resolve_color_texture.create_view(&wgpu::TextureViewDescriptor::default());

    let depth_texture = device.create_texture(&wgpu::TextureDescriptor {
        label: Some("shuttle_msaa_depth"),
        size,
        mip_level_count: 1,
        sample_count,
        dimension: wgpu::TextureDimension::D2,
        format: DEPTH_FORMAT,
        usage: wgpu::TextureUsages::RENDER_ATTACHMENT,
        view_formats: &[],
    });
    let depth_view = depth_texture.create_view(&wgpu::TextureViewDescriptor::default());

    let align = wgpu::COPY_BYTES_PER_ROW_ALIGNMENT;
    let unpadded = width * 4;
    let padded_bytes_per_row = unpadded.div_ceil(align) * align;

    let staging_buffer = device.create_buffer(&wgpu::BufferDescriptor {
        label: Some("shuttle_readback_staging"),
        size: padded_bytes_per_row as u64 * height as u64,
        usage: wgpu::BufferUsages::COPY_DST | wgpu::BufferUsages::MAP_READ,
        mapped_at_creation: false,
    });

    RenderTargets {
        width,
        height,
        padded_bytes_per_row,
        msaa_color_view,
        resolve_color_texture,
        resolve_color_view,
        depth_view,
        staging_buffer,
    }
}

#[derive(Copy, Clone)]
enum TextureKind {
    BaseColorSrgb,
    LinearOrm,
    TangentNormal,
}

fn upload_pbr_texture(
    device: &wgpu::Device,
    queue: &wgpu::Queue,
    label: &str,
    src: &RgbaImageData,
    kind: TextureKind,
    max_dim: u32,
) -> wgpu::TextureView {
    let mut cur_w = src.width.max(1);
    let mut cur_h = src.height.max(1);
    let mut cur_pixels = src.pixels.clone();

    // Respect GPU max texture dimension gracefully if a huge texture is loaded on a low-limit adapter.
    while cur_w > max_dim || cur_h > max_dim {
        let (nw, nh, npix) = downsample_mip_2x(cur_w, cur_h, &cur_pixels, kind);
        cur_w = nw;
        cur_h = nh;
        cur_pixels = npix;
    }

    let mip_level_count = cur_w.max(cur_h).ilog2() + 1;
    let format = match kind {
        TextureKind::BaseColorSrgb => wgpu::TextureFormat::Rgba8UnormSrgb,
        TextureKind::LinearOrm | TextureKind::TangentNormal => wgpu::TextureFormat::Rgba8Unorm,
    };

    let texture = device.create_texture(&wgpu::TextureDescriptor {
        label: Some(label),
        size: wgpu::Extent3d {
            width: cur_w,
            height: cur_h,
            depth_or_array_layers: 1,
        },
        mip_level_count,
        sample_count: 1,
        dimension: wgpu::TextureDimension::D2,
        format,
        usage: wgpu::TextureUsages::TEXTURE_BINDING | wgpu::TextureUsages::COPY_DST,
        view_formats: &[],
    });

    for mip in 0..mip_level_count {
        queue.write_texture(
            wgpu::TexelCopyTextureInfo {
                texture: &texture,
                mip_level: mip,
                origin: wgpu::Origin3d::ZERO,
                aspect: wgpu::TextureAspect::All,
            },
            &cur_pixels,
            wgpu::TexelCopyBufferLayout {
                offset: 0,
                bytes_per_row: Some(cur_w * 4),
                rows_per_image: Some(cur_h),
            },
            wgpu::Extent3d {
                width: cur_w,
                height: cur_h,
                depth_or_array_layers: 1,
            },
        );
        if mip + 1 < mip_level_count {
            let (nw, nh, npix) = downsample_mip_2x(cur_w, cur_h, &cur_pixels, kind);
            cur_w = nw;
            cur_h = nh;
            cur_pixels = npix;
        }
    }

    texture.create_view(&wgpu::TextureViewDescriptor::default())
}

fn srgb_u8_to_linear_lut() -> [f32; 256] {
    let mut lut = [0.0f32; 256];
    for (i, slot) in lut.iter_mut().enumerate() {
        let x = i as f32 / 255.0;
        *slot = if x <= 0.04045 {
            x / 12.92
        } else {
            ((x + 0.055) / 1.055).powf(2.4)
        };
    }
    lut
}

fn linear_to_srgb_u8(c: f32) -> u8 {
    let x = c.clamp(0.0, 1.0);
    let s = if x <= 0.0031308 {
        x * 12.92
    } else {
        1.055 * x.powf(1.0 / 2.4) - 0.055
    };
    (s.clamp(0.0, 1.0) * 255.0 + 0.5) as u8
}

fn downsample_mip_2x(
    width: u32,
    height: u32,
    pixels: &[u8],
    kind: TextureKind,
) -> (u32, u32, Vec<u8>) {
    let nw = (width / 2).max(1);
    let nh = (height / 2).max(1);
    let sw = width as usize;
    let sh = height as usize;
    let mut out = vec![0u8; (nw as usize) * (nh as usize) * 4];

    match kind {
        TextureKind::BaseColorSrgb => {
            let lut = srgb_u8_to_linear_lut();
            for y in 0..nh as usize {
                let sy0 = (y * 2).min(sh - 1);
                let sy1 = (sy0 + 1).min(sh - 1);
                for x in 0..nw as usize {
                    let sx0 = (x * 2).min(sw - 1);
                    let sx1 = (sx0 + 1).min(sw - 1);
                    let idxs = [
                        (sy0 * sw + sx0) * 4,
                        (sy0 * sw + sx1) * 4,
                        (sy1 * sw + sx0) * 4,
                        (sy1 * sw + sx1) * 4,
                    ];
                    let mut r = 0.0f32;
                    let mut g = 0.0f32;
                    let mut b = 0.0f32;
                    let mut a = 0u32;
                    for &o in &idxs {
                        r += lut[pixels[o] as usize];
                        g += lut[pixels[o + 1] as usize];
                        b += lut[pixels[o + 2] as usize];
                        a += pixels[o + 3] as u32;
                    }
                    let dst = (y * (nw as usize) + x) * 4;
                    out[dst] = linear_to_srgb_u8(r * 0.25);
                    out[dst + 1] = linear_to_srgb_u8(g * 0.25);
                    out[dst + 2] = linear_to_srgb_u8(b * 0.25);
                    out[dst + 3] = ((a + 2) / 4) as u8;
                }
            }
        }
        TextureKind::LinearOrm => {
            for y in 0..nh as usize {
                let sy0 = (y * 2).min(sh - 1);
                let sy1 = (sy0 + 1).min(sh - 1);
                for x in 0..nw as usize {
                    let sx0 = (x * 2).min(sw - 1);
                    let sx1 = (sx0 + 1).min(sw - 1);
                    let idxs = [
                        (sy0 * sw + sx0) * 4,
                        (sy0 * sw + sx1) * 4,
                        (sy1 * sw + sx0) * 4,
                        (sy1 * sw + sx1) * 4,
                    ];
                    let dst = (y * (nw as usize) + x) * 4;
                    for ch in 0..4 {
                        let sum: u32 = idxs.iter().map(|&o| pixels[o + ch] as u32).sum();
                        out[dst + ch] = ((sum + 2) / 4) as u8;
                    }
                }
            }
        }
        TextureKind::TangentNormal => {
            for y in 0..nh as usize {
                let sy0 = (y * 2).min(sh - 1);
                let sy1 = (sy0 + 1).min(sh - 1);
                for x in 0..nw as usize {
                    let sx0 = (x * 2).min(sw - 1);
                    let sx1 = (sx0 + 1).min(sw - 1);
                    let idxs = [
                        (sy0 * sw + sx0) * 4,
                        (sy0 * sw + sx1) * 4,
                        (sy1 * sw + sx0) * 4,
                        (sy1 * sw + sx1) * 4,
                    ];
                    let mut v = Vec3::ZERO;
                    for &o in &idxs {
                        let nx = (pixels[o] as f32 / 255.0) * 2.0 - 1.0;
                        let ny = (pixels[o + 1] as f32 / 255.0) * 2.0 - 1.0;
                        let nz = (pixels[o + 2] as f32 / 255.0) * 2.0 - 1.0;
                        v += Vec3::new(nx, ny, nz);
                    }
                    let n = v.normalize_or(Vec3::Z);
                    let dst = (y * (nw as usize) + x) * 4;
                    out[dst] = ((n.x * 0.5 + 0.5).clamp(0.0, 1.0) * 255.0 + 0.5) as u8;
                    out[dst + 1] = ((n.y * 0.5 + 0.5).clamp(0.0, 1.0) * 255.0 + 0.5) as u8;
                    out[dst + 2] = ((n.z * 0.5 + 0.5).clamp(0.0, 1.0) * 255.0 + 0.5) as u8;
                    out[dst + 3] = 255;
                }
            }
        }
    }

    (nw, nh, out)
}
