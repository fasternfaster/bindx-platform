# Memory Management

The RPCMEM APIs provide a set of APIs to allocate memory from the Android side with the intent of sharing it with the DSP via FastRPC calls. Different types of memory and caching options are available depending on the needs of the application.

The advantage of using the RPCMEM APIs over the Android ION memory allocator is that it both allocates the memory and registers the buffers to the FastRPC framework.

***Notes:***

* On the simulator, `rpcmem` APIs such as `rpcmem_to_fd`, `rpcmem_alloc`, `rpcmem_alloc2` or `rpcmem_free` are implemented in the sim_utils library. On target, those APIs are implemented in one of the `libadsprpc.so`, `libcdsprpc.so` or `libsdsprpc.so` libraries present in the system partitions of the HLOS image (usually `/vendor` or `/usr`).
