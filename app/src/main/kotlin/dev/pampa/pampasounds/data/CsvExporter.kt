package dev.pampa.pampasounds.data

import android.content.Context
import dev.antigravity.fluidengine.ui.fluid.share.FluidShareFiles
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Exports a recorded session as a calibrated CSV (1 second per row, decimal point + comma separator
 * for spreadsheet compatibility across Google Sheets, Numbers, LibreOffice and Excel).
 */
class CsvExporter(private val context: Context, private val repository: SessionRepository) {

  suspend fun exportFile(session: SessionEntity): File = withContext(Dispatchers.IO) {
    val samples = repository.samples(session.id)
    val zone = ZoneId.systemDefault()
    val clock = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.ROOT)
    val fileStamp = DateTimeFormatter.ofPattern("yyyyMMdd-HHmm", Locale.ROOT)
    val offset = session.offsetDb
    fun level(value: Float?) = value?.let { "%.1f".format(Locale.ROOT, it + offset) } ?: ""

    val started = Instant.ofEpochMilli(session.startedAt).atZone(zone)
    val file = FluidShareFiles.newFile(context, "pampa-sounds-${fileStamp.format(started)}.csv")
    file.bufferedWriter().use { out ->
      out.appendLine("second,time,LAeq,LCeq,LZeq,LAFmax,LAFmin,LCFmax,LZFmax,LZpeak")
      for (sample in samples) {
        val time = started.plusSeconds(sample.second.toLong())
        out.append(sample.second.toString()).append(',')
          .append(clock.format(time)).append(',')
          .append(level(sample.eqA)).append(',')
          .append(level(sample.eqC)).append(',')
          .append(level(sample.eqZ)).append(',')
          .append(level(sample.maxA)).append(',')
          .append(level(sample.minA)).append(',')
          .append(level(sample.maxC)).append(',')
          .append(level(sample.maxZ)).append(',')
          .append(level(sample.peak))
          .appendLine()
      }
    }
    file
  }
}
