//! JNI boundary for the Crythst Boost engine.
//!
//! Only fixed-size records and direct `ByteBuffer`s cross the boundary. No
//! Java objects are retained by native code.

use std::panic::{catch_unwind, AssertUnwindSafe};
use std::ptr;

use crythst_boost_core::{
    Engine, RawRecord, SectionMask, Stats, RECORD_BYTES, RECORD_FIELDS,
};
use jni::objects::{JByteBuffer, JClass, JLongArray};
use jni::sys::{jboolean, jint, jlong, JNI_FALSE, JNI_TRUE};
use jni::JNIEnv;

const JNI_OK: jint = 0;
const JNI_ERR: jint = -1;

#[inline]
unsafe fn engine_mut<'a>(handle: jlong) -> Option<&'a mut Engine> {
    if handle == 0 {
        None
    } else {
        Some(&mut *(handle as *mut Engine))
    }
}

unsafe fn output_ptr<'a>(
    env: &mut JNIEnv<'a>,
    buffer: &JByteBuffer<'a>,
    required: usize,
) -> Option<*mut u8> {
    let capacity = env.get_direct_buffer_capacity(buffer).ok()?;
    if capacity < required {
        return None;
    }
    env.get_direct_buffer_address(buffer).ok()
}

#[no_mangle]
pub extern "system" fn Java_io_mikaple_crythst_boost_nativebridge_NativeBridge_createEngine(
    _env: JNIEnv,
    _class: JClass,
    max_chained: jint,
    skip_air: jboolean,
    redstone_experiments: jboolean,
) -> jlong {
    match catch_unwind(AssertUnwindSafe(|| {
        Box::into_raw(Box::new(Engine::new(
            max_chained,
            skip_air != JNI_FALSE,
            redstone_experiments != JNI_FALSE,
        ))) as jlong
    })) {
        Ok(handle) => handle,
        Err(_) => 0,
    }
}

#[no_mangle]
pub extern "system" fn Java_io_mikaple_crythst_boost_nativebridge_NativeBridge_destroyEngine(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
) {
    if handle == 0 {
        return;
    }
    let _ = catch_unwind(AssertUnwindSafe(|| unsafe {
        drop(Box::from_raw(handle as *mut Engine));
    }));
}

#[no_mangle]
pub extern "system" fn Java_io_mikaple_crythst_boost_nativebridge_NativeBridge_setSectionMask(
    env: JNIEnv,
    _class: JClass,
    handle: jlong,
    sx: jint,
    sy: jint,
    sz: jint,
    mask: JLongArray,
) -> jint {
    let result = catch_unwind(AssertUnwindSafe(|| unsafe {
        let Some(engine) = engine_mut(handle) else {
            return JNI_ERR;
        };
        let length = env.get_array_length(&mask).unwrap_or(0);
        if length != 64 {
            return JNI_ERR;
        }
        let mut words = [0i64; 64];
        if env.get_long_array_region(&mask, 0, &mut words).is_err() {
            return JNI_ERR;
        }
        let mut unsigned = [0u64; 64];
        for (dst, src) in unsigned.iter_mut().zip(words.iter()) {
            *dst = *src as u64;
        }
        engine.set_section_mask(sx, sy, sz, SectionMask::from_words(unsigned));
        JNI_OK
    }));
    result.unwrap_or(JNI_ERR)
}

#[no_mangle]
pub extern "system" fn Java_io_mikaple_crythst_boost_nativebridge_NativeBridge_removeSection(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    sx: jint,
    sy: jint,
    sz: jint,
) {
    let _ = catch_unwind(AssertUnwindSafe(|| unsafe {
        if let Some(engine) = engine_mut(handle) {
            engine.remove_section(sx, sy, sz);
        }
    }));
}

#[no_mangle]
pub extern "system" fn Java_io_mikaple_crythst_boost_nativebridge_NativeBridge_clearSections(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
) {
    let _ = catch_unwind(AssertUnwindSafe(|| unsafe {
        if let Some(engine) = engine_mut(handle) {
            engine.clear_sections();
        }
    }));
}

#[no_mangle]
pub extern "system" fn Java_io_mikaple_crythst_boost_nativebridge_NativeBridge_hasSection(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    sx: jint,
    sy: jint,
    sz: jint,
) -> jboolean {
    let result = catch_unwind(AssertUnwindSafe(|| unsafe {
        match engine_mut(handle) {
            Some(engine) if engine.has_section(sx, sy, sz) => JNI_TRUE,
            _ => JNI_FALSE,
        }
    }));
    result.unwrap_or(JNI_FALSE)
}

#[no_mangle]
pub extern "system" fn Java_io_mikaple_crythst_boost_nativebridge_NativeBridge_setBlock(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    packed_pos: jlong,
    air: jboolean,
) {
    let _ = catch_unwind(AssertUnwindSafe(|| unsafe {
        if let Some(engine) = engine_mut(handle) {
            engine.set_block(packed_pos, air != JNI_FALSE);
        }
    }));
}

#[no_mangle]
pub extern "system" fn Java_io_mikaple_crythst_boost_nativebridge_NativeBridge_setConfig(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    skip_air: jboolean,
    max_chained: jint,
) {
    let _ = catch_unwind(AssertUnwindSafe(|| unsafe {
        if let Some(engine) = engine_mut(handle) {
            engine.set_skip_air(skip_air != JNI_FALSE);
            engine.set_max_chained(max_chained);
        }
    }));
}

#[no_mangle]
pub extern "system" fn Java_io_mikaple_crythst_boost_nativebridge_NativeBridge_step<'a>(
    mut env: JNIEnv<'a>,
    _class: JClass,
    handle: jlong,
    input: JByteBuffer<'a>,
    input_count: jint,
    output: JByteBuffer<'a>,
) -> jint {
    let result = catch_unwind(AssertUnwindSafe(|| unsafe {
        let Some(engine) = engine_mut(handle) else {
            return JNI_ERR;
        };
        if input_count < 0 {
            return JNI_ERR;
        }
        let input_capacity = env.get_direct_buffer_capacity(&input).unwrap_or(0);
        let needed = (input_count as usize) * RECORD_BYTES;
        if input_capacity < needed {
            return JNI_ERR;
        }
        let input_ptr = match env.get_direct_buffer_address(&input) {
            Ok(ptr) => ptr,
            Err(_) => return JNI_ERR,
        };
        let output_ptr = match output_ptr(&mut env, &output, RECORD_BYTES) {
            Some(ptr) => ptr,
            None => return JNI_ERR,
        };

        for index in 0..input_count as usize {
            let record = RawRecord::read(input_ptr.add(index * RECORD_BYTES));
            if !engine.push_record(record) {
                return JNI_ERR;
            }
        }
        engine.note_batch(input_count as usize);

        match engine.step() {
            crythst_boost_core::StepResult::Idle => 0,
            crythst_boost_core::StepResult::Exec(exec) => {
                exec.to_record().write(output_ptr);
                1
            }
        }
    }));
    result.unwrap_or(JNI_ERR)
}

#[no_mangle]
pub extern "system" fn Java_io_mikaple_crythst_boost_nativebridge_NativeBridge_resolveMultiOrientation(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    orientation_index: jint,
) -> jint {
    let result = catch_unwind(AssertUnwindSafe(|| unsafe {
        match engine_mut(handle) {
            Some(engine) => {
                if engine.resolve_multi_orientation(orientation_index) {
                    JNI_OK
                } else {
                    JNI_ERR
                }
            }
            None => JNI_ERR,
        }
    }));
    result.unwrap_or(JNI_ERR)
}

#[no_mangle]
pub extern "system" fn Java_io_mikaple_crythst_boost_nativebridge_NativeBridge_reset(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
) {
    let _ = catch_unwind(AssertUnwindSafe(|| unsafe {
        if let Some(engine) = engine_mut(handle) {
            engine.reset();
        }
    }));
}

#[no_mangle]
pub extern "system" fn Java_io_mikaple_crythst_boost_nativebridge_NativeBridge_getStats<'a>(
    mut env: JNIEnv<'a>,
    _class: JClass,
    handle: jlong,
    output: JByteBuffer<'a>,
) -> jint {
    let result = catch_unwind(AssertUnwindSafe(|| unsafe {
        let Some(engine) = engine_mut(handle) else {
            return JNI_ERR;
        };
        let Some(ptr) = output_ptr(&mut env, &output, std::mem::size_of::<Stats>()) else {
            return JNI_ERR;
        };
        let stats = engine.stats();
        ptr::copy_nonoverlapping(
            &stats as *const Stats as *const u8,
            ptr,
            std::mem::size_of::<Stats>(),
        );
        JNI_OK
    }));
    result.unwrap_or(JNI_ERR)
}

/// Sanity constant exposed for tooling; Java uses its own copy.
#[no_mangle]
pub extern "system" fn Java_io_mikaple_crythst_boost_nativebridge_NativeBridge_recordBytes(
    _env: JNIEnv,
    _class: JClass,
) -> jint {
    RECORD_BYTES as jint
}

#[no_mangle]
pub extern "system" fn Java_io_mikaple_crythst_boost_nativebridge_NativeBridge_recordFields(
    _env: JNIEnv,
    _class: JClass,
) -> jint {
    RECORD_FIELDS as jint
}
