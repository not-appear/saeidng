package com.v2ray.ang.dto.entities

data class WebDavConfig(
    val baseUrl: String,
    val username: String? = null,
    val password: String? = null,
    val remoteBasePath: String = "/",
    // SaeidNG: very long timeout so large backups (e.g. ~60 MB) can finish
    // uploading over a slow connection instead of failing at 30 s.
    val timeoutSeconds: Long = 3600
)