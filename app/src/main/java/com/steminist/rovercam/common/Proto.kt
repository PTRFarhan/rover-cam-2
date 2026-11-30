package com.steminist.rovercam.common

import java.util.UUID

object Proto {
    /** UUID layanan RFCOMM Bluetooth RoverCam */
    val BT_UUID: UUID = UUID.fromString("7a3c1e52-8f4b-4d2a-9c61-5b0e2f9d4a11")
    /** Tipe layanan mDNS/NSD agar viewer bisa menemukan kamera di WiFi yang sama */
    const val NSD_TYPE = "_rovercam._tcp."
    const val NSD_PREFIX = "RoverCam-"
    /** Batas penonton online (tiap penonton = 1 stream upload di 4G) */
    const val MAX_ONLINE_VIEWERS = 3
}
