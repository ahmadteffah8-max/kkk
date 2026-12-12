@file:OptIn(UnstableApi::class)

package com.nexa.files.vault

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import java.io.EOFException
import java.io.IOException

/** Streams and decrypts a vault file on demand for ExoPlayer; nothing is ever written to disk. */
class VaultDataSource : BaseDataSource(false) {
    private var reader: VaultCodec.Reader? = null
    private var uri: Uri? = null
    private var pos = 0L
    private var remaining = 0L

    override fun open(dataSpec: DataSpec): Long {
        uri = dataSpec.uri
        transferInitializing(dataSpec)
        val id = dataSpec.uri.host ?: dataSpec.uri.schemeSpecificPart.trim('/')
        val r = try { Vault.reader(id) } catch (e: VaultException) { throw IOException(e) }
        reader = r
        if (dataSpec.position > r.plainSize) throw IOException(EOFException())
        pos = dataSpec.position
        remaining = if (dataSpec.length == C.LENGTH_UNSET.toLong()) r.plainSize - pos else minOf(dataSpec.length, r.plainSize - pos)
        transferStarted(dataSpec)
        return remaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (remaining == 0L) return C.RESULT_END_OF_INPUT
        val r = reader ?: return C.RESULT_END_OF_INPUT
        val n = try { r.readAt(pos, buffer, offset, minOf(length.toLong(), remaining).toInt()) }
        catch (e: VaultCodec.FormatException) { throw IOException(e) }
        if (n <= 0) return C.RESULT_END_OF_INPUT
        pos += n; remaining -= n
        bytesTransferred(n)
        return n
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        reader?.close(); reader = null
        if (uri != null) { uri = null; transferEnded() }
    }

    companion object {
        fun factory(): DataSource.Factory = DataSource.Factory { VaultDataSource() }
        fun uriFor(id: String): Uri = Uri.parse("nexa-vault://$id")
    }
}
