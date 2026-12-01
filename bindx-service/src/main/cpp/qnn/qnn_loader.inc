// Part of qnn_engine.cpp. #included there so the engine stays one translation unit.
// Not compiled on its own.

    bool loadBinaryFromFd(
        int fd,
        const std::string& label,
        const std::vector<std::string>& candidateGraphNames,
        void*& outMappedBuf,
        size_t& outMappedSize,
        QnnContext_Handle_t& outContext,
        Qnn_GraphHandle_t& outGraph,
        QnnSystemContext_Handle_t& outSysCtx,
        std::vector<Qnn_Tensor_t>& outInputs,
        std::vector<Qnn_Tensor_t>& outOutputs
    ) {
        if (fd < 0) {
            __android_log_print(ANDROID_LOG_ERROR, TAG, "Invalid fd=%d for %s", fd, label.c_str());
            return false;
        }
        struct stat st;
        if (fstat(fd, &st) != 0 || st.st_size <= 0) {
            __android_log_print(ANDROID_LOG_ERROR, TAG, "Failed to fstat model binary: %s", label.c_str());
            return false;
        }
        size_t fileSize = static_cast<size_t>(st.st_size);
        void* mapped = mmap(nullptr, fileSize, PROT_READ, MAP_SHARED, fd, 0);

        if (mapped == MAP_FAILED || mapped == nullptr) {
            __android_log_print(ANDROID_LOG_ERROR, TAG, "mmap failed on %s (errno: %d)", label.c_str(), errno);
            return false;
        }

        QnnContext_Handle_t context = nullptr;
        if (qnnContextCreateFromBinaryFn_) {
            Qnn_ErrorHandle_t err = qnnContextCreateFromBinaryFn_(
                backendHandle_,
                deviceHandle_,
                nullptr,
                mapped,
                fileSize,
                &context,
                nullptr
            );
            if (err != QNN_SUCCESS || context == nullptr) {
                __android_log_print(ANDROID_LOG_ERROR, TAG, "QnnContext_createFromBinary failed for %s (err: %llu)", label.c_str(), (unsigned long long)err);
                munmap(mapped, fileSize);
                return false;
            }
        } else {
            __android_log_print(ANDROID_LOG_ERROR, TAG, "qnnContextCreateFromBinaryFn_ is null");
            munmap(mapped, fileSize);
            return false;
        }

        QnnSystemContext_Handle_t sysCtx = nullptr;
        if (!qnnSysCreateFn_ || !qnnSysGetMetadataFn_ ||
            qnnSysCreateFn_(&sysCtx) != QNN_SUCCESS || !sysCtx) {
            __android_log_print(ANDROID_LOG_ERROR, TAG, "Unable to create QNN system context for %s", label.c_str());
            if (sysCtx && qnnSysFreeFn_) qnnSysFreeFn_(sysCtx);
            if (qnnContextFreeFn_) qnnContextFreeFn_(context, nullptr);
            munmap(mapped, fileSize);
            return false;
        }

        const QnnSystemContext_BinaryInfo_t* binaryInfo = nullptr;
        Qnn_ErrorHandle_t metadataErr = qnnSysGetMetadataFn_(sysCtx, mapped, fileSize, &binaryInfo);
        if (metadataErr != QNN_SUCCESS || !binaryInfo) {
            __android_log_print(ANDROID_LOG_ERROR, TAG, "Unable to read QNN graph metadata for %s (err: %llu)",
                                label.c_str(), (unsigned long long)metadataErr);
            if (qnnSysFreeFn_) qnnSysFreeFn_(sysCtx);
            if (qnnContextFreeFn_) qnnContextFreeFn_(context, nullptr);
            munmap(mapped, fileSize);
            return false;
        }

        const std::string& path = label;

        uint32_t numGraphs = 0;
        QnnSystemContext_GraphInfo_t* graphs = nullptr;
        if (binaryInfo->version == QNN_SYSTEM_CONTEXT_BINARY_INFO_VERSION_1) {
            numGraphs = binaryInfo->contextBinaryInfoV1.numGraphs;
            graphs = binaryInfo->contextBinaryInfoV1.graphs;
        } else if (binaryInfo->version == QNN_SYSTEM_CONTEXT_BINARY_INFO_VERSION_2) {
            numGraphs = binaryInfo->contextBinaryInfoV2.numGraphs;
            graphs = binaryInfo->contextBinaryInfoV2.graphs;
        } else if (binaryInfo->version == QNN_SYSTEM_CONTEXT_BINARY_INFO_VERSION_3) {
            numGraphs = binaryInfo->contextBinaryInfoV3.numGraphs;
            graphs = binaryInfo->contextBinaryInfoV3.graphs;
        }

        struct GraphTensorMetadata {
            const char* name = nullptr;
            uint32_t numInputs = 0;
            Qnn_Tensor_t* inputs = nullptr;
            uint32_t numOutputs = 0;
            Qnn_Tensor_t* outputs = nullptr;
        };
        auto readGraphMetadata = [](QnnSystemContext_GraphInfo_t& graphInfo) {
            GraphTensorMetadata metadata;
            if (graphInfo.version == QNN_SYSTEM_CONTEXT_GRAPH_INFO_VERSION_1) {
                metadata.name = graphInfo.graphInfoV1.graphName;
                metadata.numInputs = graphInfo.graphInfoV1.numGraphInputs;
                metadata.inputs = graphInfo.graphInfoV1.graphInputs;
                metadata.numOutputs = graphInfo.graphInfoV1.numGraphOutputs;
                metadata.outputs = graphInfo.graphInfoV1.graphOutputs;
            } else if (graphInfo.version == QNN_SYSTEM_CONTEXT_GRAPH_INFO_VERSION_2) {
                metadata.name = graphInfo.graphInfoV2.graphName;
                metadata.numInputs = graphInfo.graphInfoV2.numGraphInputs;
                metadata.inputs = graphInfo.graphInfoV2.graphInputs;
                metadata.numOutputs = graphInfo.graphInfoV2.numGraphOutputs;
                metadata.outputs = graphInfo.graphInfoV2.graphOutputs;
            } else if (graphInfo.version == QNN_SYSTEM_CONTEXT_GRAPH_INFO_VERSION_3) {
                metadata.name = graphInfo.graphInfoV3.graphName;
                metadata.numInputs = graphInfo.graphInfoV3.numGraphInputs;
                metadata.inputs = graphInfo.graphInfoV3.graphInputs;
                metadata.numOutputs = graphInfo.graphInfoV3.numGraphOutputs;
                metadata.outputs = graphInfo.graphInfoV3.graphOutputs;
            }
            return metadata;
        };

        int selectedGraphIndex = -1;
        for (uint32_t graphIndex = 0; graphs && graphIndex < numGraphs; ++graphIndex) {
            GraphTensorMetadata graphMetadata = readGraphMetadata(graphs[graphIndex]);
            if (!graphMetadata.name) continue;
            if (std::find(candidateGraphNames.begin(), candidateGraphNames.end(), graphMetadata.name) != candidateGraphNames.end()) {
                selectedGraphIndex = static_cast<int>(graphIndex);
                break;
            }
        }
        if (selectedGraphIndex < 0 && numGraphs == 1 && graphs) selectedGraphIndex = 0;
        if (selectedGraphIndex < 0 || !qnnGraphRetrieveFn_) {
            __android_log_print(ANDROID_LOG_ERROR, TAG, "No matching graph in %s (%u graphs)", path.c_str(), numGraphs);
            if (qnnSysFreeFn_) qnnSysFreeFn_(sysCtx);
            if (qnnContextFreeFn_) qnnContextFreeFn_(context, nullptr);
            munmap(mapped, fileSize);
            return false;
        }

        GraphTensorMetadata selectedGraph = readGraphMetadata(graphs[selectedGraphIndex]);
        if (!selectedGraph.name || selectedGraph.numInputs == 0 || !selectedGraph.inputs ||
            selectedGraph.numOutputs == 0 || !selectedGraph.outputs) {
            __android_log_print(ANDROID_LOG_ERROR, TAG, "Incomplete graph metadata in %s", path.c_str());
            if (qnnSysFreeFn_) qnnSysFreeFn_(sysCtx);
            if (qnnContextFreeFn_) qnnContextFreeFn_(context, nullptr);
            munmap(mapped, fileSize);
            return false;
        }
        std::string foundGraphName = selectedGraph.name;
        Qnn_GraphHandle_t graph = nullptr;
        Qnn_ErrorHandle_t graphErr = qnnGraphRetrieveFn_(context, foundGraphName.c_str(), &graph);
        if (graphErr != QNN_SUCCESS || !graph) {
            __android_log_print(ANDROID_LOG_ERROR, TAG, "Failed to retrieve graph '%s' from %s (err: %llu)",
                                foundGraphName.c_str(), path.c_str(), (unsigned long long)graphErr);
            if (qnnSysFreeFn_) qnnSysFreeFn_(sysCtx);
            if (qnnContextFreeFn_) qnnContextFreeFn_(context, nullptr);
            munmap(mapped, fileSize);
            return false;
        }
        if ((selectedGraph.numInputs > 0 && !selectedGraph.inputs) ||
            (selectedGraph.numOutputs > 0 && !selectedGraph.outputs)) {
            __android_log_print(ANDROID_LOG_ERROR, TAG, "Incomplete tensor metadata for graph '%s'", foundGraphName.c_str());
            if (qnnSysFreeFn_) qnnSysFreeFn_(sysCtx);
            if (qnnContextFreeFn_) qnnContextFreeFn_(context, nullptr);
            munmap(mapped, fileSize);
            return false;
        }

        __android_log_print(ANDROID_LOG_INFO, TAG, "Retrieved graph '%s' from %s (%u inputs, %u outputs)",
                            foundGraphName.c_str(), path.c_str(), selectedGraph.numInputs, selectedGraph.numOutputs);
        outInputs.assign(selectedGraph.inputs, selectedGraph.inputs + selectedGraph.numInputs);
        outOutputs.assign(selectedGraph.outputs, selectedGraph.outputs + selectedGraph.numOutputs);
        for (uint32_t i = 0; i < selectedGraph.numInputs; ++i) {
            float inputScale = 0.0f;
            int32_t inputOffset = 0;
            const bool hasInputQuantization = getTensorScaleOffset(outInputs[i], inputScale, inputOffset);
            __android_log_print(ANDROID_LOG_INFO, TAG,
                "  Input [%u]: name='%s' dtype=0x%04x quant=%d scale=%.8g offset=%d",
                i, getTensorName(outInputs[i]), static_cast<unsigned int>(getTensorDataType(outInputs[i])),
                hasInputQuantization ? 1 : 0, inputScale, inputOffset);
        }
        for (uint32_t i = 0; i < selectedGraph.numOutputs; ++i) {
            float outputScale = 0.0f;
            int32_t outputOffset = 0;
            const bool hasOutputQuantization = getTensorScaleOffset(outOutputs[i], outputScale, outputOffset);
            __android_log_print(ANDROID_LOG_INFO, TAG,
                "  Output [%u]: name='%s' dtype=0x%04x quant=%d scale=%.8g offset=%d",
                i, getTensorName(outOutputs[i]), static_cast<unsigned int>(getTensorDataType(outOutputs[i])),
                hasOutputQuantization ? 1 : 0, outputScale, outputOffset);
        }

        madvise(mapped, fileSize, MADV_WILLNEED);
        outMappedBuf = mapped;
        outMappedSize = fileSize;
        outContext = context;
        outGraph = graph;
        outSysCtx = sysCtx;
        return true;
    }

    bool loadBinaryAndRetrieveGraph(
        const std::string& path,
        const std::vector<std::string>& candidateGraphNames,
        void*& outMappedBuf,
        size_t& outMappedSize,
        QnnContext_Handle_t& outContext,
        Qnn_GraphHandle_t& outGraph,
        QnnSystemContext_Handle_t& outSysCtx,
        std::vector<Qnn_Tensor_t>& outInputs,
        std::vector<Qnn_Tensor_t>& outOutputs
    ) {
        int fd = open(path.c_str(), O_RDONLY);
        if (fd < 0) {
            __android_log_print(ANDROID_LOG_ERROR, TAG, "Failed to open model binary: %s (errno: %d)", path.c_str(), errno);
            return false;
        }
        bool ok = loadBinaryFromFd(
            fd,
            path,
            candidateGraphNames,
            outMappedBuf,
            outMappedSize,
            outContext,
            outGraph,
            outSysCtx,
            outInputs,
            outOutputs
        );
        close(fd);
        return ok;
    }

    bool resolveQnnSymbols() {
        if (symbolsResolved_) return true;

        std::vector<std::string> candidateHtpPaths;
        if (!nativeLibraryDir_.empty()) {
            candidateHtpPaths.push_back(nativeLibraryDir_ + "/libQnnHtp.so");
        }
        candidateHtpPaths.push_back("/vendor/lib64/snap/libQnnHtp.so");
        candidateHtpPaths.push_back("/system/vendor/lib64/snap/libQnnHtp.so");
        candidateHtpPaths.push_back("/vendor/lib64/hw/audio/libQnnHtp.so");
        candidateHtpPaths.push_back("/vendor/lib64/libQnnHtp.so");
        candidateHtpPaths.push_back("/system/lib64/libQnnHtp.so");
        candidateHtpPaths.push_back("libQnnHtp.so");

        for (const auto& path : candidateHtpPaths) {
            libQnnHtp_ = dlopen(path.c_str(), RTLD_NOW | RTLD_LOCAL);
            if (libQnnHtp_) {
                __android_log_print(ANDROID_LOG_INFO, TAG, "Successfully loaded libQnnHtp from: %s", path.c_str());
                break;
            } else {
                __android_log_print(ANDROID_LOG_DEBUG, TAG, "Candidate path %s failed dlopen: %s", path.c_str(), dlerror());
            }
        }

        if (!libQnnHtp_) {
            __android_log_print(ANDROID_LOG_WARN, TAG, "libQnnHtp.so not found in candidate paths (dlerror: %s)", dlerror());
            return false;
        }

        // 1. Check direct symbols first
        qnnContextCreateFromBinaryFn_ = (QnnContext_createFromBinary_fn_t)dlsym(libQnnHtp_, "QnnContext_createFromBinary");
        qnnContextFreeFn_ = (QnnContext_free_fn_t)dlsym(libQnnHtp_, "QnnContext_free");
        qnnBackendFreeFn_ = (QnnBackend_free_fn_t)dlsym(libQnnHtp_, "QnnBackend_free");
        qnnGraphRetrieveFn_ = (QnnGraph_retrieve_fn_t)dlsym(libQnnHtp_, "QnnGraph_retrieve");
        qnnGraphExecuteFn_ = (QnnGraph_execute_fn_t)dlsym(libQnnHtp_, "QnnGraph_execute");

        // 2. Fallback: resolve via QnnInterface_getProviders (standard QNN SDK architecture)
        if (!qnnContextCreateFromBinaryFn_) {
            auto getProviders = (decltype(&QnnInterface_getProviders))dlsym(libQnnHtp_, "QnnInterface_getProviders");
            if (getProviders) {
                const QnnInterface_t** providerList = nullptr;
                uint32_t numProviders = 0;
                Qnn_ErrorHandle_t err = getProviders(&providerList, &numProviders);
                __android_log_print(ANDROID_LOG_INFO, TAG, "QnnInterface_getProviders returned err=%llu, numProviders=%u",
                                    (unsigned long long)err, numProviders);
                if (err == 0 && numProviders > 0 && providerList && providerList[0]) {
                    const QnnInterface_t* provider = providerList[0];
                    __android_log_print(ANDROID_LOG_INFO, TAG,
                        "QnnInterface: backendId=%u providerName=%s coreApi=%u.%u.%u backendApi=%u.%u.%u",
                        provider->backendId,
                        provider->providerName ? provider->providerName : "(null)",
                        provider->apiVersion.coreApiVersion.major,
                        provider->apiVersion.coreApiVersion.minor,
                        provider->apiVersion.coreApiVersion.patch,
                        provider->apiVersion.backendApiVersion.major,
                        provider->apiVersion.backendApiVersion.minor,
                        provider->apiVersion.backendApiVersion.patch);

                    qnnBackendCreateFn_ = provider->QNN_INTERFACE_VER_NAME.backendCreate;
                    qnnBackendFreeFn_ = provider->QNN_INTERFACE_VER_NAME.backendFree;
                    qnnContextCreateFromBinaryFn_ = provider->QNN_INTERFACE_VER_NAME.contextCreateFromBinary;
                    qnnContextFreeFn_ = provider->QNN_INTERFACE_VER_NAME.contextFree;
                    qnnGraphRetrieveFn_ = provider->QNN_INTERFACE_VER_NAME.graphRetrieve;
                    qnnGraphExecuteFn_ = provider->QNN_INTERFACE_VER_NAME.graphExecute;

                    if (!backendHandle_ && qnnBackendCreateFn_) {
                        Qnn_ErrorHandle_t bErr = qnnBackendCreateFn_(nullptr, nullptr, &backendHandle_);
                        __android_log_print(ANDROID_LOG_INFO, TAG, "QnnBackend_create returned: %llu, backendHandle: %p",
                                            (unsigned long long)bErr, backendHandle_);
                    }
                }
            }
        }

        if (!qnnContextCreateFromBinaryFn_ || !backendHandle_) {
            __android_log_print(ANDROID_LOG_WARN, TAG, "QNN HTP initialization failed (createCtx=%p, backendHandle=%p)",
                                qnnContextCreateFromBinaryFn_, backendHandle_);
            dlclose(libQnnHtp_);
            libQnnHtp_ = nullptr;
            return false;
        }

        // 3. Resolve libQnnSystem.so for context metadata parsing
        if (!libQnnSystem_) {
            if (!nativeLibraryDir_.empty()) {
                libQnnSystem_ = dlopen((nativeLibraryDir_ + "/libQnnSystem.so").c_str(), RTLD_NOW | RTLD_LOCAL);
            }
            if (!libQnnSystem_) {
                libQnnSystem_ = dlopen("libQnnSystem.so", RTLD_NOW | RTLD_LOCAL);
            }
            if (libQnnSystem_) {
                auto getSysProviders = (decltype(&QnnSystemInterface_getProviders))dlsym(libQnnSystem_, "QnnSystemInterface_getProviders");
                if (getSysProviders) {
                    const QnnSystemInterface_t** sysProviders = nullptr;
                    uint32_t numSysProviders = 0;
                    if (getSysProviders(&sysProviders, &numSysProviders) == QNN_SUCCESS && numSysProviders > 0 && sysProviders && sysProviders[0]) {
                        qnnSysCreateFn_ = sysProviders[0]->QNN_SYSTEM_INTERFACE_VER_NAME.systemContextCreate;
                        qnnSysGetMetadataFn_ = sysProviders[0]->QNN_SYSTEM_INTERFACE_VER_NAME.systemContextGetMetaData;
                        qnnSysFreeFn_ = sysProviders[0]->QNN_SYSTEM_INTERFACE_VER_NAME.systemContextFree;
                    }
                }
                __android_log_print(ANDROID_LOG_INFO, TAG, "libQnnSystem.so symbols resolved (create=%p, getMetadata=%p)", qnnSysCreateFn_, qnnSysGetMetadataFn_);
            } else {
                __android_log_print(ANDROID_LOG_WARN, TAG, "libQnnSystem.so could not be opened: %s", dlerror());
            }
        }

        symbolsResolved_ = true;
        __android_log_print(ANDROID_LOG_INFO, TAG, "QNN HTP symbols successfully resolved (createCtx=%p, retrieveGraph=%p, executeGraph=%p, backend=%p)",
                            qnnContextCreateFromBinaryFn_, qnnGraphRetrieveFn_, qnnGraphExecuteFn_, backendHandle_);
        return true;
    }
