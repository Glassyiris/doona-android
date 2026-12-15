package dev.doona.android.feature.model

import androidx.compose.runtime.Immutable
import java.time.LocalDate

/** One of the two files honk loads, in the order their page lists them. */
internal enum class RvGeoKind { GeoIp, GeoSite }

/** Where honk takes its download addresses from: its built-in list, the configuration file, or what the user set. */
internal enum class RvGeoOrigin { Default, Config, Custom }

/** How honk's downloads leave the phone: through the routing rules, through one group, or straight out. */
internal enum class RvGeoRoute { Routing, Group, Direct }

/**
 * A loaded file as honk reports it: its release [date] in the phone's zone, its [size] in bytes, whether its download
 * matched the checksum ([verified]), the address it is configured from ([source]) and the one it was downloaded from
 * ([fetched], null for a file honk did not download). Null where honk gives no value.
 */
@Immutable
internal data class RvGeoFile(
    val kind: RvGeoKind,
    val date: LocalDate?,
    val size: Long?,
    val verified: Boolean?,
    val source: String?,
    val fetched: String?,
)

/**
 * The loaded [files] and the last update attempt: when honk last checked ([checkedAt]) and last replaced a file
 * ([updatedAt]), in epoch milliseconds, and the code of the error that ended the last attempt ([error]). Null where
 * honk has not done it yet. [updating]: an update is pending or running, asked here, elsewhere or by the schedule.
 * [canUpdate]: honk takes an update request at all.
 */
@Immutable
internal data class RvGeoDetails(
    val files: List<RvGeoFile>,
    val checkedAt: Long?,
    val updatedAt: Long?,
    val error: String?,
    val updating: Boolean = false,
    val canUpdate: Boolean = true,
)

/**
 * The download addresses honk uses, in fallback order, for each file ([geoip], [geosite]) and where they come from
 * ([origin]); [max] is the most addresses honk takes for one file. [route] is how downloads leave the phone, with the
 * [group] a group route goes through (null when none is stored any more).
 */
@Immutable
internal data class RvGeoSources(
    val origin: RvGeoOrigin,
    val geoip: List<String>,
    val geosite: List<String>,
    val max: Int,
    val route: RvGeoRoute?,
    val group: String?,
)
