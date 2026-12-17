package com.example.jobwidget.ui

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.util.LruCache
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.jobwidget.data.AppPreferences
import com.example.jobwidget.data.GovBdSslHelper
import com.example.jobwidget.databinding.ActivityPdfViewerBinding
import com.example.jobwidget.databinding.ItemPdfPageBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

class PdfViewerActivity : AppCompatActivity() {

    private lateinit var binding: ActivityPdfViewerBinding
    private var fileDescriptor: ParcelFileDescriptor? = null
    private var pdfRenderer: PdfRenderer? = null
    private val renderMutex = Mutex()
    private var pageAdapter: PdfPagesAdapter? = null
    private var currentPdfFile: File? = null
    private var currentTitle: String = "Job Circular"

    companion object {
        private const val EXTRA_PDF_URL = "extra_pdf_url"
        private const val EXTRA_TITLE = "extra_title"
        private const val EXTRA_ORG_SHORT = "extra_org_short"

        fun createIntent(
            context: Context,
            pdfUrl: String,
            title: String,
            orgShortName: String
        ): Intent {
            return Intent(context, PdfViewerActivity::class.java).apply {
                putExtra(EXTRA_PDF_URL, pdfUrl)
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_ORG_SHORT, orgShortName)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityPdfViewerBinding.inflate(layoutInflater)
        setContentView(binding.root)
        EdgeToEdgeUtils.setup(this, binding.topPdfBar, binding.rvPdfPages, binding.fabSharePdf)

        val pdfUrl = intent.getStringExtra(EXTRA_PDF_URL).orEmpty()
        val title = intent.getStringExtra(EXTRA_TITLE).orEmpty().ifBlank { "Circular PDF" }
        val orgShort = intent.getStringExtra(EXTRA_ORG_SHORT).orEmpty().ifBlank { "GOVT" }

        currentTitle = "$orgShort • $title"
        binding.tvPdfTitle.text = currentTitle
        binding.btnBack.setOnClickListener { finish() }
        binding.fabSharePdf.setOnClickListener { shareCurrentPdf() }

        if (pdfUrl.isBlank()) {
            showError("Invalid circular URL.")
            return
        }

        val layoutManager = LinearLayoutManager(this)
        binding.rvPdfPages.layoutManager = layoutManager
        binding.rvPdfPages.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                val total = pageAdapter?.itemCount ?: 0
                if (total <= 0) return
                val pos = layoutManager.findFirstVisibleItemPosition().coerceAtLeast(0)
                binding.tvPageIndicator.text = "${pos + 1} / $total"
            }
        })

        loadAndDownloadPdf(pdfUrl, orgShort)
    }

    private fun loadAndDownloadPdf(pdfUrl: String, orgShort: String) {
        binding.progressPdf.visibility = View.VISIBLE
        binding.tvPdfError.visibility = View.GONE
        binding.tvDownloadStatus.text = "Downloading circular…"

        lifecycleScope.launch {
            try {
                val (localFile, downloadLocationText) = withContext(Dispatchers.IO) {
                    val fileName = buildFileName(pdfUrl, orgShort)
                    val cacheDir = File(filesDir, "circulars").apply { mkdirs() }
                    val cachedFile = File(cacheDir, fileName)
                    val marker = File(cacheDir, "$fileName.exported")

                    if (cachedFile.exists() && (cachedFile.length() == 0L || !hasValidMediaHeader(cachedFile))) {
                        cachedFile.delete()
                        marker.delete()
                    }

                    if (!cachedFile.exists() || cachedFile.length() == 0L) {
                        downloadFile(pdfUrl, cachedFile)
                    }

                    val exportedLabel = if (!marker.exists()) {
                        val savedDesc = saveCopyToDownloads(cachedFile, fileName)
                        marker.writeText(savedDesc)
                        savedDesc
                    } else {
                        marker.readText().ifBlank { "Saved to Downloads" }
                    }

                    cachedFile to exportedLabel
                }

                openRenderer(localFile, downloadLocationText)
            } catch (e: Exception) {
                showError("Failed to open PDF: ${e.message ?: "Network error"}", pdfUrl)
            }
        }
    }

    private fun buildFileName(pdfUrl: String, orgShort: String): String {
        val rawSeg = Uri.parse(pdfUrl).lastPathSegment?.trim().orEmpty()
        val ext = listOf(".pdf", ".png", ".jpg", ".jpeg").firstOrNull { rawSeg.endsWith(it, true) }
        val rawName = if (ext != null) rawSeg else "circular.pdf"
        val cleanOrg = orgShort.replace(Regex("[^A-Za-z0-9_-]"), "_").ifBlank { "DOC" }
        val shortHash = (pdfUrl.hashCode().toLong() and 0x7fffffffL) % 100_000L
        return "${cleanOrg}_${shortHash}_$rawName"
    }

    @Throws(IOException::class)
    private fun downloadFile(pdfUrl: String, destFile: File) {
        val client = GovBdSslHelper.configure(
            OkHttpClient.Builder()
                .connectTimeout(20, TimeUnit.SECONDS)
                .readTimeout(60, TimeUnit.SECONDS)
        ).build()

        val userAgent = runCatching { WebSettings.getDefaultUserAgent(this) }
            .getOrDefault("Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36")

        val reqBuilder = Request.Builder()
            .url(pdfUrl)
            .header("User-Agent", userAgent)

        if (pdfUrl.contains("teletalk.com.bd", ignoreCase = true)) {
            val token = AppPreferences.getToken(this).trim()
            if (token.isNotEmpty()) {
                reqBuilder.header("Authorization", "Bearer $token")
            }
        }
        if (pdfUrl.contains("bb.org.bd", ignoreCase = true)) {
            reqBuilder.header("Referer", BscsPortalActivity.PORTAL_URL)
        }
        val cookies = runCatching { CookieManager.getInstance().getCookie(pdfUrl) }.getOrNull()
        if (!cookies.isNullOrBlank()) {
            reqBuilder.header("Cookie", cookies)
        }

        client.newCall(reqBuilder.build()).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("HTTP ${response.code}")
            }
            val body = response.body ?: throw IOException("Empty response")
            val tempFile = File(destFile.parentFile, "${destFile.name}.tmp")
            body.byteStream().use { input ->
                tempFile.outputStream().use { output ->
                    input.copyTo(output)
                }
            }
            if (!hasValidMediaHeader(tempFile)) {
                tempFile.delete()
                destFile.delete()
                throw IOException("Portal verification or HTML response instead of PDF")
            }
            if (!tempFile.renameTo(destFile)) {
                tempFile.copyTo(destFile, overwrite = true)
                tempFile.delete()
            }
        }
    }

    private fun detectMediaKind(file: File): String {
        if (!file.exists() || file.length() < 4) return "invalid"
        val head = ByteArray(12)
        val n = runCatching { file.inputStream().use { it.read(head) } }.getOrDefault(0)
        if (n < 4) return "invalid"
        if (head[0] == '%'.code.toByte() && head[1] == 'P'.code.toByte() &&
            head[2] == 'D'.code.toByte() && head[3] == 'F'.code.toByte()
        ) {
            return "pdf"
        }
        if (head[0] == 0x89.toByte() && head[1] == 0x50.toByte() &&
            head[2] == 0x4E.toByte() && head[3] == 0x47.toByte()
        ) {
            return "image"
        }
        if (head[0] == 0xFF.toByte() && head[1] == 0xD8.toByte() && head[2] == 0xFF.toByte()) {
            return "image"
        }
        return "invalid"
    }

    private fun hasValidMediaHeader(file: File): Boolean = detectMediaKind(file) != "invalid"

    private fun mimeTypeForFile(file: File): String {
        val lower = file.name.lowercase()
        return when {
            lower.endsWith(".png") -> "image/png"
            lower.endsWith(".jpg") || lower.endsWith(".jpeg") -> "image/jpeg"
            else -> "application/pdf"
        }
    }

    private fun saveCopyToDownloads(sourceFile: File, fileName: String): String {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                    put(MediaStore.Downloads.MIME_TYPE, mimeTypeForFile(sourceFile))
                    put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/CFGovtJobs")
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                if (uri != null) {
                    contentResolver.openOutputStream(uri)?.use { out ->
                        sourceFile.inputStream().use { inp -> inp.copyTo(out) }
                    }
                    values.clear()
                    values.put(MediaStore.Downloads.IS_PENDING, 0)
                    contentResolver.update(uri, values, null, null)
                    "Downloaded to Downloads/CFGovtJobs/$fileName"
                } else {
                    "Cached offline"
                }
            } else {
                val dir = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: filesDir
                dir.mkdirs()
                val outFile = File(dir, fileName)
                sourceFile.copyTo(outFile, overwrite = true)
                "Saved to ${outFile.name}"
            }
        } catch (_: Exception) {
            "Cached offline"
        }
    }

    private fun openRenderer(file: File, statusLabel: String) {
        val kind = detectMediaKind(file)
        val isImage = kind == "image" || (kind == "invalid" && (
            file.name.endsWith(".png", true) ||
                file.name.endsWith(".jpg", true) ||
                file.name.endsWith(".jpeg", true)
            ))
        if (isImage) {
            val bmp = runCatching { BitmapFactory.decodeFile(file.absolutePath) }.getOrNull()
            if (bmp == null) {
                showError("Could not decode circular image.")
                return
            }
            currentPdfFile = file
            binding.progressPdf.visibility = View.GONE
            binding.tvDownloadStatus.text = statusLabel
            binding.tvPageIndicator.text = "1 / 1"
            binding.fabSharePdf.visibility = View.VISIBLE
            val adapter = PdfPagesAdapter(renderer = null, singleImage = bmp)
            pageAdapter = adapter
            binding.rvPdfPages.adapter = adapter
            return
        }
        try {
            val pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            val renderer = PdfRenderer(pfd)
            fileDescriptor = pfd
            pdfRenderer = renderer
            currentPdfFile = file

            val count = renderer.pageCount
            binding.progressPdf.visibility = View.GONE
            binding.tvDownloadStatus.text = statusLabel
            binding.tvPageIndicator.text = if (count > 0) "1 / $count" else "0 / 0"
            binding.fabSharePdf.visibility = View.VISIBLE

            val adapter = PdfPagesAdapter(renderer = renderer, singleImage = null)
            pageAdapter = adapter
            binding.rvPdfPages.adapter = adapter
        } catch (e: Exception) {
            showError("Could not render PDF: ${e.message ?: "Invalid file"}")
        }
    }

    private fun shareCurrentPdf() {
        val file = currentPdfFile
        if (file == null || !file.exists()) {
            Toast.makeText(this, "PDF is still loading", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = mimeTypeForFile(file)
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, currentTitle)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(shareIntent, "Share Circular PDF"))
        } catch (_: Exception) {
            Toast.makeText(this, "Unable to share PDF", Toast.LENGTH_SHORT).show()
        }
    }

    private fun showError(msg: String, fallbackUrl: String? = null) {
        binding.progressPdf.visibility = View.GONE
        binding.tvDownloadStatus.text = "Error"
        binding.tvPdfError.visibility = View.VISIBLE
        val isBb = fallbackUrl?.contains("bb.org.bd", ignoreCase = true) == true
        if (isBb && fallbackUrl != null) {
            binding.tvPdfError.text =
                "Bangladesh Bank PDF requires portal verification.\n\nTap here to open & verify in BB Portal"
            binding.tvPdfError.setOnClickListener {
                startActivity(
                    BscsPortalActivity.createIntent(
                        context = this,
                        url = fallbackUrl,
                        allowDirectPdfInWebView = true
                    )
                )
            }
        } else {
            binding.tvPdfError.text = msg
            binding.tvPdfError.setOnClickListener(null)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        pageAdapter?.clearCache()
        try {
            pdfRenderer?.close()
        } catch (_: Exception) {
        }
        try {
            fileDescriptor?.close()
        } catch (_: Exception) {
        }
    }

    private inner class PdfPagesAdapter(
        private val renderer: PdfRenderer?,
        private val singleImage: Bitmap?
    ) : RecyclerView.Adapter<PdfPagesAdapter.PageViewHolder>() {

        private val cache = object : LruCache<Int, Bitmap>(4) {
            override fun entryRemoved(
                evicted: Boolean,
                key: Int?,
                oldValue: Bitmap?,
                newValue: Bitmap?
            ) {
                // Let GC handle bitmaps cleanly without recycling while bound
            }
        }

        fun clearCache() {
            cache.evictAll()
        }

        override fun getItemCount(): Int = if (singleImage != null) 1 else (renderer?.pageCount ?: 0)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PageViewHolder {
            val itemBinding = ItemPdfPageBinding.inflate(
                LayoutInflater.from(parent.context),
                parent,
                false
            )
            return PageViewHolder(itemBinding)
        }

        override fun onBindViewHolder(holder: PageViewHolder, position: Int) {
            holder.bind(position)
        }

        inner class PageViewHolder(
            private val itemBinding: ItemPdfPageBinding
        ) : RecyclerView.ViewHolder(itemBinding.root) {

            private var boundPosition = -1

            fun bind(position: Int) {
                boundPosition = position
                if (singleImage != null) {
                    itemBinding.tvPageLabel.text = "Circular"
                    itemBinding.ivPdfPage.setImageBitmap(singleImage)
                    return
                }
                val activeRenderer = renderer ?: return
                itemBinding.tvPageLabel.text = "Page ${position + 1} of ${activeRenderer.pageCount}"

                val cached = cache.get(position)
                if (cached != null && !cached.isRecycled) {
                    itemBinding.ivPdfPage.setImageBitmap(cached)
                    return
                }

                itemBinding.ivPdfPage.setImageBitmap(null)
                lifecycleScope.launch {
                    val bitmap = withContext(Dispatchers.IO) {
                        renderPage(activeRenderer, position)
                    }
                    if (bitmap != null && boundPosition == position) {
                        cache.put(position, bitmap)
                        itemBinding.ivPdfPage.setImageBitmap(bitmap)
                    }
                }
            }

            private suspend fun renderPage(activeRenderer: PdfRenderer, pageIndex: Int): Bitmap? = renderMutex.withLock {
                if (pageIndex < 0 || pageIndex >= activeRenderer.pageCount) return@withLock null
                return@withLock try {
                    activeRenderer.openPage(pageIndex).use { page ->
                        val screenWidth = (resources.displayMetrics.widthPixels - 40).coerceAtLeast(720)
                        // Render at ~2.2x display width (capped safely) so text stays crisp when zoomed in
                        val desiredWidth = (screenWidth * 2.2f).coerceAtMost(2400f)
                        val maxSideScale = 3200f / maxOf(page.width, page.height).coerceAtLeast(1)
                        val scale = (desiredWidth / page.width)
                            .coerceIn(1.8f, 3.6f)
                            .coerceAtMost(maxSideScale)
                        val width = (page.width * scale).toInt().coerceAtLeast(1)
                        val height = (page.height * scale).toInt().coerceAtLeast(1)
                        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                        bmp.eraseColor(Color.WHITE)
                        page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        bmp
                    }
                } catch (_: Exception) {
                    null
                }
            }
        }
    }
}
