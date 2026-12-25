package vn.uit.healthos.core.time

import java.time.format.DateTimeFormatter

/** Time of day as the app shows it, e.g. "07:30". */
internal val CLOCK_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
