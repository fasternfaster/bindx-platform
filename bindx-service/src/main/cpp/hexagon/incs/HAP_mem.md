# HAP_mem APIs

## Overview
The HAP_mem APIs provide functionality available from the DSP to

* allocate and free memory - HAP_malloc() and HAP_free()
* map and unmap ION buffers allocated on the application processor and passed to the DSP using file descriptors - HAP_mmap() and HAP_munmap()
* get heap statistics and set properties - HAP_mem_get_stats(), HAP_mem_set_grow_size(), HAP_mmap_get(), HAP_mem_set_heap_thresholds() and HAP_mmap_put()
* allocate and free APPS memory - HAP_apps_mem_request() and HAP_apps_mem_release()

## Memory mapping

Mapping APIs are useful to maintain a mapping of an apps buffer to the NSP across multiple FastRPC calls.
In that scenario, the application processor allocates ION memory and passes the file descriptor to the DSP.
The DSP then uses the HAP_mem APIs to map the buffer onto the DSP and obtain a memory pointer. The mapping will remain valid until the buffer is unmapped.

## Memory allocation

HAP_malloc and HAP_free are simple wrappers around the DSP malloc and free functions.
If a user memory allocation request cannot be fulfilled with the existing DSP heap, the FastRPC
runtime will attempt to grow the DSP heap by reserving additional memory from the HLOS.

The HAP_set_grow_size API can be called to configure the minimum and maximum size that should be added to the DSP heap when one of these growth events occurs.
If many growth events are anticipated, it may be appropriate to set a larger growth rate to reduce the number of growth events.  However, increasing
the heap more than necessary will impact HLOS performance.  Therefore, care must be taken in finding the appropriate growth rate for a given application.

Here is how the min and max values set by the HAP_set_grow_size control the growth of the heap:

    min_grow_bytes = MIN(max,MAX(min,min_grow_bytes));

    // The value will be aligned to the next 1MB boundary.

    actual_grow_bytes = min_grow_bytes + request_size
    actual_grow_bytes = ALIGN(actual_grow_bytes,0x100000)

`HAP_apps_mem_request()` and `HAP_apps_mem_release()` APIs can be called from the DSP to allocate APPS memory and map the same memory on the DSP if required.

These HAP request and release APIs are recommended when the user wants greater control over the DSP virtual address space: unlike `malloc` and `free`, these APIs guarantee that the memory will be mapped when allocated and unmapped when freed.

The mapping on the DSP can be controlled using the `flags` parameter in `HAP_apps_mem_request()`:

    * `HAP_MEM_FLAGS_SKIP_DSP_MAP` results in skipping the mapping on the DSP. In that case, the user needs to map the DSP memory by calling `HAP_mmap()`. This approach is useful when a user wants to map a buffer onto the DSP with custom cache flags.

    * `HAP_MEM_FLAGS_DSP_MAP` results in mapping the buffer on the DSP upon calling `HAP_apps_mem_request()`.

`HAP_apps_mem_release()` will always free the allocated HLOS memory but will only unmap the buffer on the DSP if the flag `HAP_MEM_FLAGS_DSP_MAP` was used when calling `HAP_apps_mem_request()`.

***NOTE***
If HAP_MEM_FLAGS_SKIP_DSP_MAP flag was used when calling `HAP_apps_mem_request()`, and the memory was mapped later using `HAP_mmap()`, then the user needs to unmap DSP memory by calling `HAP_munmap()`.

## Memory statistics

HAP_mem_get_stats is useful when called at the beginning and end of an application to check for any memory leaks.

## Memory request API
HAP_mem_request is the request API, which supports different request types. Requests supported are:

* `HAP_MEM_LOG_BLOCKS`: This request will log all the heap blocks to the csv file named 'hprt_block_info_<asid>.csv'. For parsing use [QMemCheck tool](../../tools/qmemcheck.html).
    If block info logging is successful - 0 will be returned back by the HAP_mem_request. This request doesn't need any payload to be assigned.
* `HAP_MEM_SET_MARKER`: This request is to mark instances for leak detection. The markers can be START or END markers.
    When START marker is called, a marker instance number will be returned back to the caller of the API (if the request is SUCCESS(0)) in the payload member: mem_marker_payload.
    When END marker is called, the caller should fill the instance number for which the marker needs to be ended.
	If the request is success, all the leaks from the START to END of that instance will be logged to hprt_leak_block_info_<asid>_<instance_num>.csv
* `HAP_MEM_MAP`: This request is to create a DSP mapping for a shared buffer.
    To create the mapping at a reserved va, the start address needs to be specified in the `addr` field of the payload.
    If the request is SUCCESS(0), the `dsp_va` member of payload will hold the mapped virtual address (VA).
* `HAP_MEM_UNMAP`: This request is to unmap the memory region on the DSP.
    The payload structure for this request can be referred to in `HAP_mem_unmap_t`. The starting VA and length of buffer need to be passed as the payload members `dsp_va` and `len`.
    If the request is SUCCESS(0), the VA mapping is removed from the DSP.
* `HAP_RESERVE_VA`: This request is to reserve VA space on the DSP without creating any mappings.
    The payload structure for this request can be referred to in `HAP_mem_reserve_t`.
    To reserve VA in extended space, use flag HAP_MEM_FLAGS_EXTENDED_MAP
    If the request is SUCCESS(0), the `dsp_va` member of payload will hold the reserved VA.
* `HAP_UNRESERVE_VA`: This request is to unreserve the VA space on the DSP.
    The payload structure for this request can be referred to in `HAP_mem_unreserve_t`. If the request is SUCCESS(0), the VA space is successfully unreserved.
* `HAP_GET_FD_INFO`: This request is to get the information associated with a previously mapped fd.
    The payload structure for this request can be referred to in `HAP_mem_get_fd_info_t`.
* `HAP_CONFIG_HEAP_RETENTION`: This request sets the minimum and maximum retention sizes (in bytes) that will be kept by heap in the recycle list.
    - `min_retain_size` must be less than or equal to `max_retain_size`; otherwise `AEE_EBADPARM` will be retruned by HAP_mem_request API.
    - `min_retain_size` and `max_retain_size` must be less than or equal to 32 MB; otherwise `AEE_EBADPARM` will be retruned by HAP_mem_request API.

    **IMPORTANT**: This API and `HAP_mem_set_grow_size` are mutually exclusive:
    - Calling `HAP_CONFIG_HEAP_RETENTION` will clear any grow size previously set using `HAP_mem_set_grow_size`
    - Calling `HAP_mem_set_grow_size` will reset the retain size to their default value - which is 0.

    Choose the memory management strategy appropriate for use case.
