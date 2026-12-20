package com.v2ray.ang.dto

data class GroupMapItem(
    var id: String,
    var remarks: String,
    // SaeidNG: stable count known before any group page loads, so tab widths
    // do not change (and the bar does not jitter) as neighbouring groups preload.
    var serverCount: Int = 0,
)
