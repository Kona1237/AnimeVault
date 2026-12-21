package pl.jankonkol.animevault

import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.Consumer
import androidx.media3.extractor.text.CuesWithTiming
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import androidx.media3.extractor.text.SubtitleParser

@androidx.media3.common.util.UnstableApi
internal class SidecarParsers(
    private val standard: SubtitleParser.Factory = DefaultSubtitleParserFactory()
) : SubtitleParser.Factory by standard {
    override fun create(format: Format): SubtitleParser {
        val parser = standard.create(format)
        if (format.sampleMimeType != MimeTypes.TEXT_VTT ||
            format.id !in setOf("vault-sidecar-pl","vault-sidecar-en")) return parser
        return object : SubtitleParser by parser {
            override fun parse(data: ByteArray, offset: Int, length: Int,
                outputOptions: SubtitleParser.OutputOptions, output: Consumer<CuesWithTiming>) {
                var end = -1L
                parser.parse(data,offset,length,outputOptions) { cue ->
                    output.accept(cue)
                    end = maxOf(end,cue.endTimeUs)
                }
                // Give the final interval an explicit boundary. Otherwise seeking past
                // its start can skip the final sample as an exhausted stream.
                if (end in 0 until Long.MAX_VALUE) output.accept(CuesWithTiming(emptyList(),end,1L))
            }
        }
    }
}
