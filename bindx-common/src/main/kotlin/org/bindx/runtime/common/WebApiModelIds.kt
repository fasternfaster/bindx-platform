package org.bindx.runtime.common

/**
 * A Web API model is its own catalog row, even when an on-device weight uses the same name.
 * The row is stored under its `webapi://endpoint/remoteId` URI. The provider still receives
 * the remote model name.
 */
object WebApiModelIds {
    const val URI_PREFIX = "webapi://"

    fun isWebApiUri(value: String): Boolean = value.startsWith(URI_PREFIX)

    /**
     * Catalog id for one Web API row. A `webapi://` [fileUri] wins, including when the
     * provider name is free. [remoteOrCatalogId] is used only when no URI is available.
     */
    fun catalogId(fileUri: String, remoteOrCatalogId: String): String {
        if (isWebApiUri(fileUri)) return fileUri
        if (isWebApiUri(remoteOrCatalogId)) return remoteOrCatalogId
        return remoteOrCatalogId
    }

    /** Model name the provider expects. A URI catalog id stores that name after the endpoint. */
    fun providerModelId(catalogId: String): String {
        if (!isWebApiUri(catalogId)) return catalogId
        val rest = catalogId.removePrefix(URI_PREFIX)
        val slash = rest.indexOf('/')
        if (slash < 0 || slash >= rest.lastIndex) return catalogId
        return rest.substring(slash + 1)
    }

    /** Endpoint id from `webapi://endpoint/remoteId`, or null when [value] is not that URI. */
    fun endpointId(value: String): String? {
        if (!isWebApiUri(value)) return null
        val rest = value.removePrefix(URI_PREFIX)
        val slash = rest.indexOf('/')
        if (slash <= 0) return null
        return rest.substring(0, slash)
    }
}
