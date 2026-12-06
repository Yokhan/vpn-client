use std::env;
use std::fs::{self, File};
use std::io::BufWriter;
use std::path::PathBuf;
use std::time::Instant;

use gates_shuttle_3d::{RenderParams, ShuttleEngine};

fn write_png(path: &PathBuf, width: u32, height: u32, rgba: &[u8]) {
    let file = File::create(path).expect("failed to create output PNG");
    let w = BufWriter::new(file);
    let mut encoder = png::Encoder::new(w, width, height);
    encoder.set_color(png::ColorType::Rgba);
    encoder.set_depth(png::BitDepth::Eight);
    let mut writer = encoder.write_header().expect("failed to write PNG header");
    writer.write_image_data(rgba).expect("failed to write PNG data");
}

struct ShotSpec {
    name: &'static str,
    width: u32,
    height: u32,
    yaw: f32,
    pitch: f32,
    roll: f32,
    thrust: f32,
    zoom: f32,
}

fn main() {
    let args: Vec<String> = env::args().collect();
    if args.len() < 3 {
        eprintln!("Usage: render_preview <input.glb> <output_dir> [size=512]");
        std::process::exit(1);
    }
    let glb_path = PathBuf::from(&args[1]);
    let out_dir = PathBuf::from(&args[2]);
    let size: u32 = args.get(3).and_then(|s| s.parse().ok()).unwrap_or(512);
    let do_bench = args.iter().any(|a| a == "--bench");
    let do_turntable = args.iter().any(|a| a == "--turntable");

    let glb_bytes = fs::read(&glb_path).expect("failed to read input GLB");
    fs::create_dir_all(&out_dir).expect("failed to create output directory");

    let t_init = Instant::now();
    let mut engine =
        ShuttleEngine::from_glb_bytes(&glb_bytes, size, size).expect("failed to initialize engine");
    let init_ms = t_init.elapsed().as_secs_f64() * 1000.0;
    println!(
        "Initialized GATES Shuttle 3D on '{}' ({}, {}x MSAA) in {:.2} ms (GLB {:.1} KB)",
        engine.adapter_name(),
        engine.adapter_backend(),
        engine.sample_count(),
        init_ms,
        glb_bytes.len() as f64 / 1024.0
    );

    let shots = [
        ShotSpec {
            name: "hero_upright_dashboard.png",
            width: 420,
            height: 560,
            yaw: 0.0,
            pitch: 8.0,
            roll: 0.0,
            thrust: 0.92,
            zoom: 0.78,
        },
        ShotSpec {
            name: "hero_icon_angle.png",
            width: size.max(768),
            height: size.max(768),
            yaw: -28.0,
            pitch: 16.0,
            roll: -12.0,
            thrust: 0.95,
            zoom: 0.95,
        },
        ShotSpec {
            name: "hero_upright_idle.png",
            width: size,
            height: size,
            yaw: 0.0,
            pitch: 8.0,
            roll: 0.0,
            thrust: 0.0,
            zoom: 0.90,
        },
    ];

    for shot in shots {
        engine
            .resize(shot.width, shot.height)
            .expect("failed to resize render target");

        // Reset particle pool cleanly between attitudes so no stale streaks bleed across shots
        let _ = engine
            .render_rgba(RenderParams {
                yaw_deg: shot.yaw,
                pitch_deg: shot.pitch,
                roll_deg: shot.roll,
                thrust: 0.0,
                dt_sec: 0.0,
                zoom: shot.zoom,
            })
            .expect("reset render failed");

        let mut rgba = Vec::new();
        let steps = if shot.thrust > 0.0 { 24 } else { 1 };
        let dt = if shot.thrust > 0.0 { 1.0 / 60.0 } else { 0.0 };
        for _ in 0..steps {
            rgba = engine
                .render_rgba(RenderParams {
                    yaw_deg: shot.yaw,
                    pitch_deg: shot.pitch,
                    roll_deg: shot.roll,
                    thrust: shot.thrust,
                    dt_sec: dt,
                    zoom: shot.zoom,
                })
                .expect("render failed");
        }
        let path = out_dir.join(shot.name);
        write_png(&path, shot.width, shot.height, &rgba);
        println!("Wrote {} ({}x{})", path.display(), shot.width, shot.height);
    }

    if do_turntable {
        let angles: [(&str, f32, f32, f32); 6] = [
            ("tt_1_left45.png", -45.0, 14.0, -8.0),
            ("tt_2_left18.png", -18.0, 10.0, -4.0),
            ("tt_3_center.png", 0.0, 8.0, 0.0),
            ("tt_4_right18.png", 18.0, 10.0, 4.0),
            ("tt_5_right45.png", 45.0, 14.0, 8.0),
            ("tt_6_high_pitch.png", -22.0, 32.0, -10.0),
        ];
        engine.resize(480, 480).expect("turntable resize failed");
        for (fname, yaw, pitch, roll) in angles {
            let mut rgba = Vec::new();
            for _ in 0..8 {
                rgba = engine
                    .render_rgba(RenderParams {
                        yaw_deg: yaw,
                        pitch_deg: pitch,
                        roll_deg: roll,
                        thrust: 0.92,
                        dt_sec: 1.0 / 60.0,
                        zoom: 0.88,
                    })
                    .expect("turntable render failed");
            }
            let path = out_dir.join(fname);
            write_png(&path, 480, 480, &rgba);
        }
        println!("TURNTABLE_DONE=OK");
    }

    if do_bench {
        for &(bw, bh, label) in &[(420u32, 560u32, "dashboard_420x560"), (768u32, 768u32, "hero_768x768")] {
            engine.resize(bw, bh).expect("bench resize failed");
            // 10 warm-up frames
            for _ in 0..10 {
                let _ = engine
                    .render_rgba(RenderParams {
                        yaw_deg: 0.0,
                        pitch_deg: 8.0,
                        roll_deg: 0.0,
                        thrust: 0.92,
                        dt_sec: 1.0 / 60.0,
                        zoom: 0.78,
                    })
                    .expect("warmup failed");
            }
            let mut times_ms = Vec::with_capacity(60);
            for i in 0..60 {
                let t0 = Instant::now();
                let _ = engine
                    .render_rgba(RenderParams {
                        yaw_deg: (i as f32) * 0.5,
                        pitch_deg: 8.0,
                        roll_deg: 0.0,
                        thrust: 0.92,
                        dt_sec: 1.0 / 60.0,
                        zoom: 0.78,
                    })
                    .expect("bench frame failed");
                times_ms.push(t0.elapsed().as_secs_f64() * 1000.0);
            }
            times_ms.sort_by(|a, b| a.partial_cmp(b).unwrap());
            let avg: f64 = times_ms.iter().sum::<f64>() / times_ms.len() as f64;
            let p50 = times_ms[times_ms.len() / 2];
            let p95 = times_ms[(times_ms.len() * 95) / 100];
            println!(
                "BENCH {} ({}x{}): avg={:.2}ms p50={:.2}ms p95={:.2}ms est_fps={:.1}",
                label,
                bw,
                bh,
                avg,
                p50,
                p95,
                1000.0 / avg.max(0.001)
            );
        }
    }
}
