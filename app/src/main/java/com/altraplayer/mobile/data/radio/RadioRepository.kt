package com.altraplayer.mobile.data.radio

/**
 * Facade over the radio providers: [SomaFmClient] is a full station directory;
 * [KexpClient] and [ClassicalKingClient] are single fixed streams. The
 * [RadioService] argument threads through so more providers can slot in later.
 * Caches the station list per service in memory for the process lifetime.
 */
class RadioRepository {

    private val soma = SomaFmClient()
    private val kexp = KexpClient()
    private val classicalKing = ClassicalKingClient()
    private val stationCache = mutableMapOf<RadioService, List<RadioStation>>()

    /** Station directory for [service], cached after the first successful fetch. */
    suspend fun stations(service: RadioService, forceRefresh: Boolean = false): List<RadioStation> {
        if (!forceRefresh) stationCache[service]?.let { return it }
        val fetched = when (service) {
            RadioService.SOMA_FM -> soma.stations()
            RadioService.KEXP -> kexp.stations()
            RadioService.CLASSICAL_KING -> classicalKing.stations()
        }
        if (fetched.isNotEmpty()) stationCache[service] = fetched
        return fetched
    }

    /** Resolve a station's playlist into a directly-playable stream URL. */
    suspend fun resolveStream(station: RadioStation): String? {
        station.streamUrl?.let { return it }
        val playlist = station.playlistUrl ?: return null
        return when (RadioService.fromId(station.serviceId)) {
            RadioService.SOMA_FM -> soma.resolveStreamUrl(playlist)
            RadioService.KEXP, RadioService.CLASSICAL_KING -> null
        }
    }

    /** Recently-played history for a station (newest first). */
    suspend fun history(service: RadioService, stationId: String): List<RadioTrack> =
        when (service) {
            RadioService.SOMA_FM -> soma.history(stationId)
            RadioService.KEXP -> kexp.history()
            RadioService.CLASSICAL_KING -> emptyList()
        }
}
