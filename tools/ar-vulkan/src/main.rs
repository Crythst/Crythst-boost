//! Headless Vulkan compute prototype for an Accelerated-Rendering-style
//! model-space vertex transform.
//!
//! This is deliberately a standalone experiment: it does not touch the
//! Minecraft client or its RenderPearl device. It exists to measure whether the
//! same compute transform is viable on Vulkan before adding raw Vulkan interop
//! to the mod.

use ash::vk;
use std::error::Error;
use std::ffi::CStr;
use std::fs::File;
use std::time::Instant;

const GROUP_SIZE: u32 = 128;

fn main() -> Result<(), Box<dyn Error>> {
    let args: Vec<String> = std::env::args().collect();
    let vertices: u32 = args.get(1).map_or(Ok(256), |v| v.parse())?;
    let instances: u32 = args.get(2).map_or(Ok(32768), |v| v.parse())?;
    let frames: u32 = args.get(3).map_or(Ok(3), |v| v.parse())?;
    let spirv_path = args
        .get(4)
        .cloned()
        .unwrap_or_else(|| "tools/ar-vulkan/transform.spv".to_owned());
    if vertices == 0 || instances == 0 || frames == 0 {
        return Err("vertices, instances and frames must be positive".into());
    }

    let total = vertices as usize * instances as usize;
    let vertex_bytes = vertices as usize * 16;
    let matrix_bytes = instances as usize * 64;
    let output_bytes = total * 16;
    println!(
        "vertices={vertices} instances={instances} transforms={total} frames={frames} output={} MiB",
        output_bytes / (1024 * 1024)
    );

    let entry = unsafe { ash::Entry::load()? };
    let app_info = vk::ApplicationInfo::default().api_version(vk::make_api_version(0, 1, 3, 0));
    let instance_info = vk::InstanceCreateInfo::default().application_info(&app_info);
    let instance = unsafe { entry.create_instance(&instance_info, None)? };

    let physical_devices = unsafe { instance.enumerate_physical_devices()? };
    let physical_device = physical_devices
        .into_iter()
        .next()
        .ok_or("no Vulkan physical device")?;
    let properties = unsafe { instance.get_physical_device_properties(physical_device) };
    let name = unsafe { CStr::from_ptr(properties.device_name.as_ptr()) }
        .to_string_lossy()
        .into_owned();
    println!("GPU: {name}");

    let queue_families =
        unsafe { instance.get_physical_device_queue_family_properties(physical_device) };
    let queue_family = queue_families
        .iter()
        .position(|family| family.queue_flags.contains(vk::QueueFlags::COMPUTE))
        .ok_or("no compute queue family")? as u32;

    let priorities = [1.0f32];
    let queue_info = vk::DeviceQueueCreateInfo::default()
        .queue_family_index(queue_family)
        .queue_priorities(&priorities);
    let device_info = vk::DeviceCreateInfo::default().queue_create_infos(std::slice::from_ref(&queue_info));
    let device = unsafe { instance.create_device(physical_device, &device_info, None)? };
    let queue = unsafe { device.get_device_queue(queue_family, 0) };

    let memory_properties =
        unsafe { instance.get_physical_device_memory_properties(physical_device) };
    let memory_type = (0..memory_properties.memory_type_count)
        .find(|&index| {
            memory_properties.memory_types[index as usize]
                .property_flags
                .contains(vk::MemoryPropertyFlags::HOST_VISIBLE | vk::MemoryPropertyFlags::HOST_COHERENT)
        })
        .ok_or("no host-visible coherent memory type")?;

    let vertex_bytes_data = make_vertices(vertices);
    let matrix_bytes_data = make_matrices(instances);
    let vertex_data = bytes_to_f32(&vertex_bytes_data);
    let matrix_data = bytes_to_f32(&matrix_bytes_data);
    let vertex_buffer = create_buffer(
        &device,
        &memory_properties,
        memory_type,
        &vertex_bytes_data,
        vk::BufferUsageFlags::STORAGE_BUFFER,
    )?;
    let matrix_buffer = create_buffer(
        &device,
        &memory_properties,
        memory_type,
        &matrix_bytes_data,
        vk::BufferUsageFlags::STORAGE_BUFFER,
    )?;
    let output_buffer = create_buffer(
        &device,
        &memory_properties,
        memory_type,
        &vec![0u8; output_bytes],
        vk::BufferUsageFlags::STORAGE_BUFFER,
    )?;

    let descriptor_layouts = [vk::DescriptorSetLayoutBinding::default()
        .binding(0)
        .descriptor_type(vk::DescriptorType::STORAGE_BUFFER)
        .descriptor_count(1)
        .stage_flags(vk::ShaderStageFlags::COMPUTE),
    vk::DescriptorSetLayoutBinding::default()
        .binding(1)
        .descriptor_type(vk::DescriptorType::STORAGE_BUFFER)
        .descriptor_count(1)
        .stage_flags(vk::ShaderStageFlags::COMPUTE),
    vk::DescriptorSetLayoutBinding::default()
        .binding(2)
        .descriptor_type(vk::DescriptorType::STORAGE_BUFFER)
        .descriptor_count(1)
        .stage_flags(vk::ShaderStageFlags::COMPUTE)];
    let dsl_info = vk::DescriptorSetLayoutCreateInfo::default().bindings(&descriptor_layouts);
    let descriptor_layout = unsafe { device.create_descriptor_set_layout(&dsl_info, None)? };

    let set_layouts = [descriptor_layout];
    let push_constant = vk::PushConstantRange::default()
        .stage_flags(vk::ShaderStageFlags::COMPUTE)
        .offset(0)
        .size(8);
    let pipeline_layout_info = vk::PipelineLayoutCreateInfo::default()
        .set_layouts(&set_layouts)
        .push_constant_ranges(std::slice::from_ref(&push_constant));
    let pipeline_layout =
        unsafe { device.create_pipeline_layout(&pipeline_layout_info, None)? };

    let mut spirv_file = File::open(&spirv_path)?;
    let spirv = ash::util::read_spv(&mut spirv_file)?;
    let module_info = vk::ShaderModuleCreateInfo::default().code(&spirv);
    let shader_module = unsafe { device.create_shader_module(&module_info, None)? };
    let entry_name = CStr::from_bytes_with_nul(b"main\0")?;
    let stage = vk::PipelineShaderStageCreateInfo::default()
        .stage(vk::ShaderStageFlags::COMPUTE)
        .module(shader_module)
        .name(entry_name);
    let pipeline_info = vk::ComputePipelineCreateInfo::default()
        .stage(stage)
        .layout(pipeline_layout);
    let pipelines = unsafe {
        device.create_compute_pipelines(vk::PipelineCache::null(), &[pipeline_info], None)
    }
    .map_err(|(_, error)| error)?;
    let pipeline = pipelines[0];

    let pool_sizes = [vk::DescriptorPoolSize::default()
        .ty(vk::DescriptorType::STORAGE_BUFFER)
        .descriptor_count(3)];
    let pool_info = vk::DescriptorPoolCreateInfo::default()
        .max_sets(1)
        .pool_sizes(&pool_sizes);
    let descriptor_pool = unsafe { device.create_descriptor_pool(&pool_info, None)? };
    let set_layouts = [descriptor_layout];
    let alloc_info = vk::DescriptorSetAllocateInfo::default()
        .descriptor_pool(descriptor_pool)
        .set_layouts(&set_layouts);
    let descriptor_sets = unsafe { device.allocate_descriptor_sets(&alloc_info)? };
    let descriptor_set = descriptor_sets[0];

    let buffer_infos = [
        vk::DescriptorBufferInfo::default()
            .buffer(vertex_buffer.buffer)
            .offset(0)
            .range(vertex_bytes as u64),
        vk::DescriptorBufferInfo::default()
            .buffer(matrix_buffer.buffer)
            .offset(0)
            .range(matrix_bytes as u64),
        vk::DescriptorBufferInfo::default()
            .buffer(output_buffer.buffer)
            .offset(0)
            .range(output_bytes as u64),
    ];
    let writes = [
        vk::WriteDescriptorSet::default()
            .dst_set(descriptor_set)
            .dst_binding(0)
            .descriptor_type(vk::DescriptorType::STORAGE_BUFFER)
            .buffer_info(std::slice::from_ref(&buffer_infos[0])),
        vk::WriteDescriptorSet::default()
            .dst_set(descriptor_set)
            .dst_binding(1)
            .descriptor_type(vk::DescriptorType::STORAGE_BUFFER)
            .buffer_info(std::slice::from_ref(&buffer_infos[1])),
        vk::WriteDescriptorSet::default()
            .dst_set(descriptor_set)
            .dst_binding(2)
            .descriptor_type(vk::DescriptorType::STORAGE_BUFFER)
            .buffer_info(std::slice::from_ref(&buffer_infos[2])),
    ];
    unsafe { device.update_descriptor_sets(&writes, &[]) };

    let command_pool_info = vk::CommandPoolCreateInfo::default()
        .queue_family_index(queue_family)
        .flags(vk::CommandPoolCreateFlags::RESET_COMMAND_BUFFER);
    let command_pool = unsafe { device.create_command_pool(&command_pool_info, None)? };
    let command_alloc = vk::CommandBufferAllocateInfo::default()
        .command_pool(command_pool)
        .level(vk::CommandBufferLevel::PRIMARY)
        .command_buffer_count(1);
    let command_buffers = unsafe { device.allocate_command_buffers(&command_alloc)? };
    let command_buffer = command_buffers[0];

    let groups = ((total as u32) + GROUP_SIZE - 1) / GROUP_SIZE;
    let begin = vk::CommandBufferBeginInfo::default()
        .flags(vk::CommandBufferUsageFlags::ONE_TIME_SUBMIT);
    unsafe { device.begin_command_buffer(command_buffer, &begin)? };
    unsafe {
        device.cmd_bind_pipeline(command_buffer, vk::PipelineBindPoint::COMPUTE, pipeline);
        device.cmd_bind_descriptor_sets(
            command_buffer,
            vk::PipelineBindPoint::COMPUTE,
            pipeline_layout,
            0,
            &[descriptor_set],
            &[],
        );
        let params = [vertices, instances];
        let param_bytes = std::slice::from_raw_parts(
            params.as_ptr() as *const u8,
            std::mem::size_of_val(&params),
        );
        device.cmd_push_constants(
            command_buffer,
            pipeline_layout,
            vk::ShaderStageFlags::COMPUTE,
            0,
            param_bytes,
        );
        device.cmd_dispatch(command_buffer, groups, 1, 1);
        let barrier = vk::MemoryBarrier::default()
            .src_access_mask(vk::AccessFlags::SHADER_WRITE)
            .dst_access_mask(vk::AccessFlags::HOST_READ);
        device.cmd_pipeline_barrier(
            command_buffer,
            vk::PipelineStageFlags::COMPUTE_SHADER,
            vk::PipelineStageFlags::HOST,
            vk::DependencyFlags::empty(),
            &[barrier],
            &[],
            &[],
        );
        device.end_command_buffer(command_buffer)?;
    }

    let cpu_start = Instant::now();
    let mut cpu_output = vec![0.0f32; total * 4];
    for _ in 0..frames {
        for instance in 0..instances as usize {
            for vertex in 0..vertices as usize {
                let matrix = &matrix_data[instance * 16..instance * 16 + 16];
                let input = &vertex_data[vertex * 4..vertex * 4 + 4];
                let output = &mut cpu_output[(instance * vertices as usize + vertex) * 4..][..4];
                output[0] = matrix[0] * input[0] + matrix[4] * input[1] + matrix[8] * input[2] + matrix[12];
                output[1] = matrix[1] * input[0] + matrix[5] * input[1] + matrix[9] * input[2] + matrix[13];
                output[2] = matrix[2] * input[0] + matrix[6] * input[1] + matrix[10] * input[2] + matrix[14];
                output[3] = matrix[3] * input[0] + matrix[7] * input[1] + matrix[11] * input[2] + matrix[15];
            }
        }
    }
    let cpu_elapsed = cpu_start.elapsed();

    let fence_info = vk::FenceCreateInfo::default();
    let fence = unsafe { device.create_fence(&fence_info, None)? };
    let submit = vk::SubmitInfo::default().command_buffers(std::slice::from_ref(&command_buffer));
    let gpu_start = Instant::now();
    unsafe {
        device.queue_submit(queue, &[submit], fence)?;
        device.wait_for_fences(&[fence], true, u64::MAX)?;
    }
    let gpu_elapsed = gpu_start.elapsed();

    let gpu_output = unsafe {
        let ptr = device.map_memory(
            output_buffer.memory,
            0,
            output_bytes as u64,
            vk::MemoryMapFlags::empty(),
        )?;
        let slice = std::slice::from_raw_parts(ptr as *const f32, total * 4);
        let result = slice.to_vec();
        device.unmap_memory(output_buffer.memory);
        result
    };

    let mut max_error = 0.0f32;
    for (a, b) in cpu_output.iter().zip(gpu_output.iter()) {
        max_error = max_error.max((a - b).abs());
    }
    let cpu_ms = cpu_elapsed.as_secs_f64() * 1000.0 / frames as f64;
    let gpu_ms = gpu_elapsed.as_secs_f64() * 1000.0 / frames as f64;
    println!("cpu: {cpu_ms:.3} ms/frame");
    println!("gpu: {gpu_ms:.3} ms/frame (submit+wait; no timestamp query)");
    println!("speedup: {:.2}x", cpu_ms / gpu_ms);
    println!("max_error: {max_error:.9}");
    println!("RESULT: {}", if max_error < 1.0e-3 { "PASS" } else { "FAIL" });

    unsafe {
        device.destroy_fence(fence, None);
        device.destroy_command_pool(command_pool, None);
        device.destroy_descriptor_pool(descriptor_pool, None);
        device.destroy_pipeline(pipeline, None);
        device.destroy_pipeline_layout(pipeline_layout, None);
        device.destroy_shader_module(shader_module, None);
        device.destroy_descriptor_set_layout(descriptor_layout, None);
        destroy_buffer(&device, output_buffer);
        destroy_buffer(&device, matrix_buffer);
        destroy_buffer(&device, vertex_buffer);
        device.destroy_device(None);
        instance.destroy_instance(None);
    }
    Ok(())
}

struct Buffer {
    buffer: vk::Buffer,
    memory: vk::DeviceMemory,
}

unsafe fn destroy_buffer(device: &ash::Device, buffer: Buffer) {
    device.destroy_buffer(buffer.buffer, None);
    device.free_memory(buffer.memory, None);
}

fn create_buffer(
    device: &ash::Device,
    memory_properties: &vk::PhysicalDeviceMemoryProperties,
    memory_type: u32,
    data: &[u8],
    usage: vk::BufferUsageFlags,
) -> Result<Buffer, Box<dyn Error>> {
    let info = vk::BufferCreateInfo::default()
        .size(data.len() as u64)
        .usage(usage)
        .sharing_mode(vk::SharingMode::EXCLUSIVE);
    let buffer = unsafe { device.create_buffer(&info, None)? };
    let requirements = unsafe { device.get_buffer_memory_requirements(buffer) };
    let alloc = vk::MemoryAllocateInfo::default()
        .allocation_size(requirements.size)
        .memory_type_index(memory_type);
    let memory = unsafe { device.allocate_memory(&alloc, None)? };
    unsafe { device.bind_buffer_memory(buffer, memory, 0)? };
    let ptr = unsafe {
        device.map_memory(memory, 0, data.len() as u64, vk::MemoryMapFlags::empty())?
    } as *mut u8;
    unsafe {
        std::ptr::copy_nonoverlapping(data.as_ptr(), ptr, data.len());
        device.unmap_memory(memory);
    }
    let _ = memory_properties;
    Ok(Buffer { buffer, memory })
}

fn bytes_to_f32(bytes: &[u8]) -> Vec<f32> {
    bytes
        .chunks_exact(4)
        .map(|chunk| f32::from_ne_bytes(chunk.try_into().unwrap()))
        .collect()
}

fn make_vertices(vertices: u32) -> Vec<u8> {
    let mut result = Vec::with_capacity(vertices as usize * 16);
    for index in 0..vertices {
        for value in [
            (index % 7) as f32 * 0.125,
            ((index / 7) % 5) as f32 * 0.25,
            ((index / 35) % 3) as f32 * 0.5,
            1.0,
        ] {
            result.extend_from_slice(&value.to_ne_bytes());
        }
    }
    result
}

fn make_matrices(instances: u32) -> Vec<u8> {
    let mut result = vec![0u8; instances as usize * 64];
    for index in 0..instances as usize {
        let mut matrix = [0.0f32; 16];
        let scale = 0.75 + (index % 17) as f32 * 0.015;
        matrix[0] = scale;
        matrix[5] = scale;
        matrix[10] = scale;
        matrix[12] = (index % 257) as f32 * 0.25;
        matrix[13] = (index % 113) as f32 * 0.5;
        matrix[14] = (index % 61) as f32 * 0.75;
        matrix[15] = 1.0;
        for (i, value) in matrix.iter().enumerate() {
            result[index * 64 + i * 4..][..4].copy_from_slice(&value.to_ne_bytes());
        }
    }
    result
}
