// Part of qnn_engine.cpp. #included there so the engine stays one translation unit.
// Not compiled on its own.

static inline void setTensorClientBuf(Qnn_Tensor_t& t, void* data, uint32_t size) {
    if (t.version == QNN_TENSOR_VERSION_1) {
        t.v1.clientBuf.data = data;
        t.v1.clientBuf.dataSize = size;
        t.v1.memType = QNN_TENSORMEMTYPE_RAW;
    } else if (t.version == QNN_TENSOR_VERSION_2) {
        t.v2.clientBuf.data = data;
        t.v2.clientBuf.dataSize = size;
        t.v2.memType = QNN_TENSORMEMTYPE_RAW;
    }
}

static inline const char* getTensorName(const Qnn_Tensor_t& t) {
    if (t.version == QNN_TENSOR_VERSION_1) return t.v1.name ? t.v1.name : "";
    if (t.version == QNN_TENSOR_VERSION_2) return t.v2.name ? t.v2.name : "";
    return "";
}

static inline Qnn_DataType_t getTensorDataType(const Qnn_Tensor_t& tensor) {
    if (tensor.version == QNN_TENSOR_VERSION_1) return tensor.v1.dataType;
    if (tensor.version == QNN_TENSOR_VERSION_2) return tensor.v2.dataType;
    return QNN_DATATYPE_UNDEFINED;
}

static bool getTensorDimensions(const Qnn_Tensor_t& tensor, std::vector<uint32_t>& dimensionsOut) {
    uint32_t rank = 0;
    uint32_t* dimensions = nullptr;
    if (tensor.version == QNN_TENSOR_VERSION_1) {
        rank = tensor.v1.rank;
        dimensions = tensor.v1.dimensions;
    } else if (tensor.version == QNN_TENSOR_VERSION_2) {
        rank = tensor.v2.rank;
        dimensions = tensor.v2.dimensions;
    }
    if (rank == 0 || dimensions == nullptr) return false;

    dimensionsOut.assign(dimensions, dimensions + rank);
    return std::all_of(dimensionsOut.begin(), dimensionsOut.end(), [](uint32_t dimension) {
        return dimension > 0;
    });
}

static bool getTensorElementCount(const Qnn_Tensor_t& tensor, size_t& elementCount) {
    std::vector<uint32_t> dimensions;
    if (!getTensorDimensions(tensor, dimensions)) return false;

    size_t count = 1;
    for (uint32_t dimension : dimensions) {
        if (count > std::numeric_limits<size_t>::max() / dimension) return false;
        count *= dimension;
    }
    elementCount = count;
    return true;
}

static inline bool getTensorScaleOffset(const Qnn_Tensor_t& t, float& scale, int32_t& offset) {
    const Qnn_QuantizeParams_t* qp = nullptr;
    if (t.version == QNN_TENSOR_VERSION_1) {
        qp = &t.v1.quantizeParams;
    } else if (t.version == QNN_TENSOR_VERSION_2) {
        qp = &t.v2.quantizeParams;
    } else {
        return false;
    }
    if (qp->quantizationEncoding == QNN_QUANTIZATION_ENCODING_SCALE_OFFSET) {
        scale = qp->scaleOffsetEncoding.scale;
        offset = qp->scaleOffsetEncoding.offset;
        return scale > 0.0f;
    }
    if (qp->quantizationEncoding == QNN_QUANTIZATION_ENCODING_BW_SCALE_OFFSET) {
        scale = qp->bwScaleOffsetEncoding.scale;
        offset = qp->bwScaleOffsetEncoding.offset;
        return scale > 0.0f;
    }
    return false;
}



/**
 * Stage context binaries named in metadata.json "model_files" (IMG-01.7.2).
 * text encoder = key containing "text_encoder", unet = "unet", vae decoder = "vae" without "encoder".
 */
struct DiffusionStageFiles {
    std::string textEncoder;
    std::string unet;
    std::string vae;
};

static bool resolveDiffusionStageFiles(const std::string& metadataJson, DiffusionStageFiles& out, std::string& error) {
    size_t filesPos = metadataJson.find("\"entry_points\"");
    if (filesPos == std::string::npos) {
        filesPos = metadataJson.find("\"model_files\"");
    }
    if (filesPos == std::string::npos) {
        error = "bindx.json has no entry_points or model_files";
        return false;
    }
    static const std::regex entryPointVal(":\\s*\"([^\"/\\\\]+\\.bin)\"");
    for (std::sregex_iterator it(metadataJson.begin() + static_cast<std::ptrdiff_t>(filesPos), metadataJson.end(), entryPointVal), end;
         it != end; ++it) {
        const std::string name = (*it)[1].str();
        std::string lower = name;
        std::transform(lower.begin(), lower.end(), lower.begin(), ::tolower);
        if (lower.find("text_encoder") != std::string::npos) {
            if (out.textEncoder.empty()) out.textEncoder = name;
        } else if (lower.find("unet") != std::string::npos) {
            if (out.unet.empty()) out.unet = name;
        } else if (lower.find("vae") != std::string::npos && lower.find("encoder") == std::string::npos) {
            if (out.vae.empty()) out.vae = name;
        }
    }
    static const std::regex binKey("\"([^\"/\\\\]+\\.bin)\"\\s*:");
    for (std::sregex_iterator it(metadataJson.begin() + static_cast<std::ptrdiff_t>(filesPos), metadataJson.end(), binKey), end;
         it != end; ++it) {
        const std::string name = (*it)[1].str();
        std::string lower = name;
        std::transform(lower.begin(), lower.end(), lower.begin(), ::tolower);
        if (lower.find("text_encoder") != std::string::npos) {
            if (out.textEncoder.empty()) out.textEncoder = name;
        } else if (lower.find("unet") != std::string::npos) {
            if (out.unet.empty()) out.unet = name;
        } else if (lower.find("vae") != std::string::npos && lower.find("encoder") == std::string::npos) {
            if (out.vae.empty()) out.vae = name;
        }
    }
    if (out.textEncoder.empty() || out.unet.empty() || out.vae.empty()) {
        error = "manifest must name a text_encoder, unet and vae .bin (found te='" + out.textEncoder +
                "' unet='" + out.unet + "' vae='" + out.vae + "')";
        return false;
    }
    return true;
}

/** Debug-only stage dump gate: adb shell setprop debug.bindx.sd_dump 1 */
static bool isStageDumpEnabled() {
    char value[PROP_VALUE_MAX] = {0};
    return __system_property_get("debug.bindx.sd_dump", value) > 0 && value[0] == '1';
}

/** QNN: float = (q + offset) * scale  =>  q = round(float / scale) - offset */
static inline uint16_t quantizeScalarU16(float value, float scale, int32_t offset) {
    int32_t q = static_cast<int32_t>(std::round(value / scale)) - offset;
    return static_cast<uint16_t>(std::clamp(q, 0, 65535));
}
