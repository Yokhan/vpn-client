use std::panic::{catch_unwind, AssertUnwindSafe};
use std::sync::Mutex;

use jni::objects::{JByteArray, JClass, JIntArray};
use jni::sys::{jboolean, jfloat, jint, jlong, JNI_FALSE, JNI_TRUE};
use jni::JNIEnv;

use crate::{RenderParams, ShuttleEngine};

type EngineHandle = Mutex<ShuttleEngine>;

#[no_mangle]
pub extern "system" fn Java_com_yokhan_gates_shared_ui_shuttle3d_NativeShuttle3D_nativeCreate(
    env: JNIEnv,
    _class: JClass,
    glb_bytes: JByteArray,
    width: jint,
    height: jint,
) -> jlong {
    let result = catch_unwind(AssertUnwindSafe(|| -> jlong {
        if glb_bytes.is_null() || width <= 0 || height <= 0 {
            return 0;
        }
        let Ok(bytes) = env.convert_byte_array(&glb_bytes) else {
            return 0;
        };
        let Ok(engine) = ShuttleEngine::from_glb_bytes(&bytes, width as u32, height as u32) else {
            return 0;
        };
        Box::into_raw(Box::new(Mutex::new(engine))) as jlong
    }));

    result.unwrap_or(0)
}

#[no_mangle]
#[allow(clippy::too_many_arguments)]
pub extern "system" fn Java_com_yokhan_gates_shared_ui_shuttle3d_NativeShuttle3D_nativeRenderFrame(
    env: JNIEnv,
    _class: JClass,
    handle: jlong,
    yaw_deg: jfloat,
    pitch_deg: jfloat,
    roll_deg: jfloat,
    thrust: jfloat,
    dt_sec: jfloat,
    zoom: jfloat,
    out_argb_pixels: JIntArray,
) -> jboolean {
    let result = catch_unwind(AssertUnwindSafe(|| -> jboolean {
        if handle == 0 || out_argb_pixels.is_null() {
            return JNI_FALSE;
        }

        let Ok(out_len) = env.get_array_length(&out_argb_pixels) else {
            return JNI_FALSE;
        };
        if out_len <= 0 {
            return JNI_FALSE;
        }

        // SAFETY: handle was created by Box::into_raw in nativeCreate and remains live until nativeDestroy.
        let mutex = unsafe { &*(handle as *const EngineHandle) };
        let Ok(mut engine) = mutex.lock() else {
            return JNI_FALSE;
        };

        let required = (engine.width() as usize).saturating_mul(engine.height() as usize);
        if (out_len as usize) < required {
            return JNI_FALSE;
        }

        let params = RenderParams {
            yaw_deg,
            pitch_deg,
            roll_deg,
            thrust,
            dt_sec,
            zoom,
        };

        let Ok(pixels) = engine.render_argb(params) else {
            return JNI_FALSE;
        };

        if env
            .set_int_array_region(&out_argb_pixels, 0, pixels)
            .is_err()
        {
            return JNI_FALSE;
        }
        JNI_TRUE
    }));

    result.unwrap_or(JNI_FALSE)
}

#[no_mangle]
pub extern "system" fn Java_com_yokhan_gates_shared_ui_shuttle3d_NativeShuttle3D_nativeResize(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    width: jint,
    height: jint,
) -> jboolean {
    let result = catch_unwind(AssertUnwindSafe(|| -> jboolean {
        if handle == 0 || width <= 0 || height <= 0 {
            return JNI_FALSE;
        }

        // SAFETY: handle was created by Box::into_raw in nativeCreate and remains live until nativeDestroy.
        let mutex = unsafe { &*(handle as *const EngineHandle) };
        let Ok(mut engine) = mutex.lock() else {
            return JNI_FALSE;
        };

        match engine.resize(width as u32, height as u32) {
            Ok(()) => JNI_TRUE,
            Err(_) => JNI_FALSE,
        }
    }));

    result.unwrap_or(JNI_FALSE)
}

#[no_mangle]
pub extern "system" fn Java_com_yokhan_gates_shared_ui_shuttle3d_NativeShuttle3D_nativeDestroy(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
) {
    let _ = catch_unwind(AssertUnwindSafe(|| {
        if handle == 0 {
            return;
        }
        // SAFETY: reconstructs and drops the Box allocated in nativeCreate exactly once.
        unsafe {
            let _ = Box::from_raw(handle as *mut EngineHandle);
        }
    }));
}
