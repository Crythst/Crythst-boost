//! JNI boundary for the Crythst Boost engine.
//!
//! Only fixed-size records and direct `ByteBuffer`s cross the boundary. No
//! Java objects are retained by native code.

use std::panic::{catch_unwind, AssertUnwindSafe};
use std::ptr;

use crythst_boost_core::wire::{source_order, Cell, WireGrid};
use crythst_boost_core::{
    Engine, RawRecord, SectionMask, Stats, TickIndex, RECORD_BYTES, RECORD_FIELDS,
};
use jni::objects::{JByteArray, JByteBuffer, JClass, JIntArray, JLongArray};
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
    skip_noop: jboolean,
    redstone_experiments: jboolean,
) -> jlong {
    match catch_unwind(AssertUnwindSafe(|| {
        Box::into_raw(Box::new(Engine::new(
            max_chained,
            skip_air != JNI_FALSE,
            skip_noop != JNI_FALSE,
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
    state_id: jint,
    air: jboolean,
) {
    let _ = catch_unwind(AssertUnwindSafe(|| unsafe {
        if let Some(engine) = engine_mut(handle) {
            engine.set_block(packed_pos, state_id as u32, air != JNI_FALSE);
        }
    }));
}

#[no_mangle]
pub extern "system" fn Java_io_mikaple_crythst_boost_nativebridge_NativeBridge_setConfig(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    skip_air: jboolean,
    skip_noop: jboolean,
    max_chained: jint,
) {
    let _ = catch_unwind(AssertUnwindSafe(|| unsafe {
        if let Some(engine) = engine_mut(handle) {
            engine.set_skip_air(skip_air != JNI_FALSE);
            engine.set_skip_noop(skip_noop != JNI_FALSE);
            engine.set_max_chained(max_chained);
        }
    }));
}

#[no_mangle]
pub extern "system" fn Java_io_mikaple_crythst_boost_nativebridge_NativeBridge_setStateFlags(
    env: JNIEnv,
    _class: JClass,
    handle: jlong,
    flags: JByteArray,
) -> jint {
    let result = catch_unwind(AssertUnwindSafe(|| unsafe {
        let Some(engine) = engine_mut(handle) else {
            return JNI_ERR;
        };
        let length = env.get_array_length(&flags).unwrap_or(0);
        if length <= 0 {
            return JNI_ERR;
        }
        let mut bytes = vec![0i8; length as usize];
        if env.get_byte_array_region(&flags, 0, &mut bytes).is_err() {
            return JNI_ERR;
        }
        engine.set_state_flags(bytes.into_iter().map(|value| value as u8).collect());
        JNI_OK
    }));
    result.unwrap_or(JNI_ERR)
}

#[no_mangle]
pub extern "system" fn Java_io_mikaple_crythst_boost_nativebridge_NativeBridge_setWireGraphEnabled(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    enabled: jboolean,
) {
    let _ = catch_unwind(AssertUnwindSafe(|| unsafe {
        if let Some(engine) = engine_mut(handle) {
            engine.enable_wire_graph(enabled != JNI_FALSE);
        }
    }));
}

#[no_mangle]
pub extern "system" fn Java_io_mikaple_crythst_boost_nativebridge_NativeBridge_wireGraphPositions(
    env: JNIEnv,
    _class: JClass,
    handle: jlong,
    output: JLongArray,
) -> jint {
    let result = catch_unwind(AssertUnwindSafe(|| unsafe {
        let Some(engine) = engine_mut(handle) else {
            return JNI_ERR;
        };
        let capacity = env.get_array_length(&output).unwrap_or(0) as usize;
        let mut positions = Vec::new();
        engine.wire_graph_positions(&mut positions);
        let count = positions.len().min(capacity);
        let mut values = vec![0i64; count];
        values.copy_from_slice(&positions[..count]);
        if env.set_long_array_region(&output, 0, &values).is_err() {
            return JNI_ERR;
        }
        count as jint
    }));
    result.unwrap_or(JNI_ERR)
}

#[no_mangle]
pub extern "system" fn Java_io_mikaple_crythst_boost_nativebridge_NativeBridge_wireGraphRemove(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    packed_pos: jlong,
) {
    let _ = catch_unwind(AssertUnwindSafe(|| unsafe {
        if let Some(engine) = engine_mut(handle) {
            engine.wire_graph_remove(packed_pos);
        }
    }));
}

#[no_mangle]
pub extern "system" fn Java_io_mikaple_crythst_boost_nativebridge_NativeBridge_wireGraphEnqueueBatch(
    env: JNIEnv,
    _class: JClass,
    handle: jlong,
    positions: JLongArray,
    count: jint,
) -> jint {
    let result = catch_unwind(AssertUnwindSafe(|| unsafe {
        let Some(engine) = engine_mut(handle) else {
            return JNI_ERR;
        };
        if count < 0 {
            return JNI_ERR;
        }
        let length = env.get_array_length(&positions).unwrap_or(0);
        if length < count {
            return JNI_ERR;
        }
        let mut values = vec![0i64; count as usize];
        if env.get_long_array_region(&positions, 0, &mut values).is_err() {
            return JNI_ERR;
        }
        for value in values {
            engine.wire_graph_enqueue(value);
        }
        JNI_OK
    }));
    result.unwrap_or(JNI_ERR)
}

#[no_mangle]
pub extern "system" fn Java_io_mikaple_crythst_boost_nativebridge_NativeBridge_wireGraphEnqueue(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    packed_pos: jlong,
) {
    let _ = catch_unwind(AssertUnwindSafe(|| unsafe {
        if let Some(engine) = engine_mut(handle) {
            engine.wire_graph_enqueue(packed_pos);
        }
    }));
}

#[no_mangle]
pub extern "system" fn Java_io_mikaple_crythst_boost_nativebridge_NativeBridge_wireGraphDrain(
    env: JNIEnv,
    _class: JClass,
    handle: jlong,
    output: JByteBuffer,
    capacity: jint,
) -> jint {
    let result = catch_unwind(AssertUnwindSafe(|| unsafe {
        let Some(engine) = engine_mut(handle) else {
            return JNI_ERR;
        };
        if capacity < 0 {
            return JNI_ERR;
        }
        let needed = (capacity as usize) * 16;
        if env.get_direct_buffer_capacity(&output).unwrap_or(0) < needed {
            return JNI_ERR;
        }
        let ptr = match env.get_direct_buffer_address(&output) {
            Ok(ptr) => ptr,
            Err(_) => return JNI_ERR,
        };
        let mut changes = Vec::new();
        let count = engine.drain_wire_graph(capacity as usize, &mut changes);
        if count < 0 {
            return JNI_ERR;
        }
        for (slot, (pos, power)) in changes.iter().enumerate() {
            let base = ptr.add(slot * 16);
            let pos_bytes = pos.to_ne_bytes();
            let power_bytes = (*power as u64).to_ne_bytes();
            ptr::copy_nonoverlapping(pos_bytes.as_ptr(), base, 8);
            ptr::copy_nonoverlapping(power_bytes.as_ptr(), base.add(8), 8);
        }
        changes.len() as jint
    }));
    result.unwrap_or(JNI_ERR)
}

#[no_mangle]
pub extern "system" fn Java_io_mikaple_crythst_boost_nativebridge_NativeBridge_setSuppressWireCallbacks(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    enabled: jboolean,
) {
    let _ = catch_unwind(AssertUnwindSafe(|| unsafe {
        if let Some(engine) = engine_mut(handle) {
            engine.set_suppress_wire_callbacks(enabled != JNI_FALSE);
        }
    }));
}

#[no_mangle]
pub extern "system" fn Java_io_mikaple_crythst_boost_nativebridge_NativeBridge_setWireCallbackCache(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    enabled: jboolean,
) {
    let _ = catch_unwind(AssertUnwindSafe(|| unsafe {
        if let Some(engine) = engine_mut(handle) {
            engine.set_wire_callback_cache(enabled != JNI_FALSE);
        }
    }));
}

#[no_mangle]
pub extern "system" fn Java_io_mikaple_crythst_boost_nativebridge_NativeBridge_setStatePowers(
    env: JNIEnv,
    _class: JClass,
    handle: jlong,
    powers: JByteArray,
) -> jint {
    let result = catch_unwind(AssertUnwindSafe(|| unsafe {
        let Some(engine) = engine_mut(handle) else {
            return JNI_ERR;
        };
        let length = env.get_array_length(&powers).unwrap_or(0);
        if length <= 0 {
            return JNI_ERR;
        }
        let mut bytes = vec![0i8; length as usize];
        if env.get_byte_array_region(&powers, 0, &mut bytes).is_err() {
            return JNI_ERR;
        }
        engine.set_state_powers(bytes.into_iter().map(|value| value as u8).collect());
        JNI_OK
    }));
    result.unwrap_or(JNI_ERR)
}

#[no_mangle]
pub extern "system" fn Java_io_mikaple_crythst_boost_nativebridge_NativeBridge_wireTargetFull(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    packed_pos: jlong,
) -> jint {
    let result = catch_unwind(AssertUnwindSafe(|| unsafe {
        match engine_mut(handle) {
            Some(engine) => engine.wire_target_full(packed_pos) as jint,
            None => JNI_ERR,
        }
    }));
    result.unwrap_or(JNI_ERR)
}

#[no_mangle]
pub extern "system" fn Java_io_mikaple_crythst_boost_nativebridge_NativeBridge_wireTargetPower(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    packed_pos: jlong,
    block_signal: jint,
) -> jint {
    let result = catch_unwind(AssertUnwindSafe(|| unsafe {
        match engine_mut(handle) {
            Some(engine) => engine
                .wire_target_power(packed_pos, block_signal.clamp(0, 15) as u8)
                as jint,
            None => JNI_ERR,
        }
    }));
    result.unwrap_or(JNI_ERR)
}

#[no_mangle]
pub extern "system" fn Java_io_mikaple_crythst_boost_nativebridge_NativeBridge_setSectionStates(
    env: JNIEnv,
    _class: JClass,
    handle: jlong,
    sx: jint,
    sy: jint,
    sz: jint,
    states: JIntArray,
) -> jint {
    let result = catch_unwind(AssertUnwindSafe(|| unsafe {
        let Some(engine) = engine_mut(handle) else {
            return JNI_ERR;
        };
        let length = env.get_array_length(&states).unwrap_or(0);
        if length != 4096 {
            return JNI_ERR;
        }
        let mut values = vec![0i32; 4096];
        if env.get_int_array_region(&states, 0, &mut values).is_err() {
            return JNI_ERR;
        }
        engine.set_section_states(
            sx,
            sy,
            sz,
            values.into_iter().map(|value| value as u32).collect(),
        );
        JNI_OK
    }));
    result.unwrap_or(JNI_ERR)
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

// ---------------------------------------------------------------------------
// Scheduled-tick next-index (optional; LevelChunkTicks stays authoritative)
// ---------------------------------------------------------------------------

#[inline]
unsafe fn tick_index_mut<'a>(handle: jlong) -> Option<&'a mut TickIndex> {
    if handle == 0 {
        None
    } else {
        Some(&mut *(handle as *mut TickIndex))
    }
}

#[no_mangle]
pub extern "system" fn Java_io_mikaple_crythst_boost_nativebridge_NativeBridge_tickIndexCreate(
    _env: JNIEnv,
    _class: JClass,
) -> jlong {
    match catch_unwind(AssertUnwindSafe(|| {
        Box::into_raw(Box::new(TickIndex::new())) as jlong
    })) {
        Ok(handle) => handle,
        Err(_) => 0,
    }
}

#[no_mangle]
pub extern "system" fn Java_io_mikaple_crythst_boost_nativebridge_NativeBridge_tickIndexDestroy(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
) {
    if handle == 0 {
        return;
    }
    let _ = catch_unwind(AssertUnwindSafe(|| unsafe {
        drop(Box::from_raw(handle as *mut TickIndex));
    }));
}

#[no_mangle]
pub extern "system" fn Java_io_mikaple_crythst_boost_nativebridge_NativeBridge_tickIndexPut(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    key: jlong,
    tick: jlong,
) {
    let _ = catch_unwind(AssertUnwindSafe(|| unsafe {
        if let Some(index) = tick_index_mut(handle) {
            index.put(key, tick);
        }
    }));
}

#[no_mangle]
pub extern "system" fn Java_io_mikaple_crythst_boost_nativebridge_NativeBridge_tickIndexRemove(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    key: jlong,
) {
    let _ = catch_unwind(AssertUnwindSafe(|| unsafe {
        if let Some(index) = tick_index_mut(handle) {
            index.remove(key);
        }
    }));
}

#[no_mangle]
pub extern "system" fn Java_io_mikaple_crythst_boost_nativebridge_NativeBridge_tickIndexClear(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
) {
    let _ = catch_unwind(AssertUnwindSafe(|| unsafe {
        if let Some(index) = tick_index_mut(handle) {
            index.clear();
        }
    }));
}

#[no_mangle]
pub extern "system" fn Java_io_mikaple_crythst_boost_nativebridge_NativeBridge_tickIndexRebuild(
    env: JNIEnv,
    _class: JClass,
    handle: jlong,
    input: JByteBuffer,
    count: jint,
) -> jint {
    let result = catch_unwind(AssertUnwindSafe(|| unsafe {
        let Some(index) = tick_index_mut(handle) else {
            return JNI_ERR;
        };
        if count < 0 {
            return JNI_ERR;
        }
        let needed = (count as usize) * 16;
        let capacity = env.get_direct_buffer_capacity(&input).unwrap_or(0);
        if capacity < needed {
            return JNI_ERR;
        }
        let ptr = match env.get_direct_buffer_address(&input) {
            Ok(ptr) => ptr,
            Err(_) => return JNI_ERR,
        };
        let mut entries = Vec::with_capacity(count as usize);
        for index in 0..count as usize {
            let base = ptr.add(index * 16);
            let mut key_bytes = [0u8; 8];
            let mut tick_bytes = [0u8; 8];
            ptr::copy_nonoverlapping(base, key_bytes.as_mut_ptr(), 8);
            ptr::copy_nonoverlapping(base.add(8), tick_bytes.as_mut_ptr(), 8);
            entries.push((
                i64::from_ne_bytes(key_bytes),
                i64::from_ne_bytes(tick_bytes),
            ));
        }
        index.rebuild(entries);
        JNI_OK
    }));
    result.unwrap_or(JNI_ERR)
}

#[no_mangle]
pub extern "system" fn Java_io_mikaple_crythst_boost_nativebridge_NativeBridge_tickIndexBeginDue(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    current_tick: jlong,
) -> jint {
    let result = catch_unwind(AssertUnwindSafe(|| unsafe {
        match tick_index_mut(handle) {
            Some(index) => index.begin_due(current_tick) as jint,
            None => JNI_ERR,
        }
    }));
    result.unwrap_or(JNI_ERR)
}

#[no_mangle]
pub extern "system" fn Java_io_mikaple_crythst_boost_nativebridge_NativeBridge_tickIndexPollPending(
    env: JNIEnv,
    _class: JClass,
    handle: jlong,
    output: JByteBuffer,
    capacity: jint,
) -> jint {
    let result = catch_unwind(AssertUnwindSafe(|| unsafe {
        let Some(index) = tick_index_mut(handle) else {
            return JNI_ERR;
        };
        if capacity < 0 {
            return JNI_ERR;
        }
        let needed = (capacity as usize) * 16;
        let out_capacity = env.get_direct_buffer_capacity(&output).unwrap_or(0);
        if out_capacity < needed {
            return JNI_ERR;
        }
        let ptr = match env.get_direct_buffer_address(&output) {
            Ok(ptr) => ptr,
            Err(_) => return JNI_ERR,
        };
        let pending = index.poll_pending(capacity as usize);
        for (slot, (tick, key)) in pending.iter().enumerate() {
            let base = ptr.add(slot * 16);
            let key_bytes = key.to_ne_bytes();
            let tick_bytes = tick.to_ne_bytes();
            ptr::copy_nonoverlapping(key_bytes.as_ptr(), base, 8);
            ptr::copy_nonoverlapping(tick_bytes.as_ptr(), base.add(8), 8);
        }
        pending.len() as jint
    }));
    result.unwrap_or(JNI_ERR)
}

#[no_mangle]
pub extern "system" fn Java_io_mikaple_crythst_boost_nativebridge_NativeBridge_tickIndexSize(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
) -> jint {
    let result = catch_unwind(AssertUnwindSafe(|| unsafe {
        match tick_index_mut(handle) {
            Some(index) => index.len() as jint,
            None => JNI_ERR,
        }
    }));
    result.unwrap_or(JNI_ERR)
}

// ---------------------------------------------------------------------------
// Redstone-wire helpers
// ---------------------------------------------------------------------------

#[no_mangle]
pub extern "system" fn Java_io_mikaple_crythst_boost_nativebridge_NativeBridge_wireSourceOrder(
    env: JNIEnv,
    _class: JClass,
    packed_pos: jlong,
) -> jni::sys::jlongArray {
    let result = catch_unwind(AssertUnwindSafe(|| {
        let order = source_order(packed_pos);
        let Ok(array) = env.new_long_array(7) else {
            return std::ptr::null_mut();
        };
        if env.set_long_array_region(&array, 0, &order).is_err() {
            return std::ptr::null_mut();
        }
        array.into_raw()
    }));
    result.unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_io_mikaple_crythst_boost_nativebridge_NativeBridge_wireSolve(
    env: JNIEnv,
    _class: JClass,
    input: JByteBuffer,
    output: JByteBuffer,
) -> jint {
    let result = catch_unwind(AssertUnwindSafe(|| unsafe {
        let input_capacity = env.get_direct_buffer_capacity(&input).unwrap_or(0);
        if input_capacity < 64 {
            return JNI_ERR;
        }
        let input_ptr = match env.get_direct_buffer_address(&input) {
            Ok(ptr) => ptr,
            Err(_) => return JNI_ERR,
        };
        let read_i64 = |offset: usize| -> i64 {
            let mut bytes = [0u8; 8];
            ptr::copy_nonoverlapping(input_ptr.add(offset), bytes.as_mut_ptr(), 8);
            i64::from_ne_bytes(bytes)
        };
        let min_x = read_i64(0) as i32;
        let min_y = read_i64(8) as i32;
        let min_z = read_i64(16) as i32;
        let size_x = read_i64(24) as usize;
        let size_y = read_i64(32) as usize;
        let size_z = read_i64(40) as usize;
        let cell_count = read_i64(48) as usize;
        if size_x == 0 || size_y == 0 || size_z == 0 {
            return JNI_ERR;
        }
        if cell_count != size_x.saturating_mul(size_y).saturating_mul(size_z) {
            return JNI_ERR;
        }
        let needed = 64 + cell_count.saturating_mul(4);
        if input_capacity < needed {
            return JNI_ERR;
        }
        let output_capacity = env.get_direct_buffer_capacity(&output).unwrap_or(0);
        if output_capacity < cell_count {
            return JNI_ERR;
        }
        let output_ptr = match env.get_direct_buffer_address(&output) {
            Ok(ptr) => ptr,
            Err(_) => return JNI_ERR,
        };

        let mut cells = Vec::with_capacity(cell_count);
        for index in 0..cell_count {
            let base = input_ptr.add(64 + index * 4);
            let kind = *base;
            let block_signal = *base.add(1);
            let power = *base.add(2);
            cells.push(Cell {
                kind,
                block_signal,
                power,
            });
        }
        let mut grid = WireGrid {
            min_x,
            min_y,
            min_z,
            size_x,
            size_y,
            size_z,
            cells,
        };
        grid.solve();
        for (index, cell) in grid.cells.iter().enumerate() {
            *output_ptr.add(index) = cell.power;
        }
        cell_count as jint
    }));
    result.unwrap_or(JNI_ERR)
}

#[no_mangle]
pub extern "system" fn Java_io_mikaple_crythst_boost_nativebridge_NativeBridge_recordFields(
    _env: JNIEnv,
    _class: JClass,
) -> jint {
    RECORD_FIELDS as jint
}
