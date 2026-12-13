package vxfive.iox

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.concurrent.thread

data class Video(val id: String, val title: String, val channel: String, val thumb: String)

class MainActivity : AppCompatActivity() {
    private val items = mutableListOf<Video>()
    private lateinit var adapter: VideoAdapter
    private lateinit var status: TextView
    private val prefs by lazy { getSharedPreferences("vxfive", Context.MODE_PRIVATE) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        status = findViewById(R.id.tvStatus)
        val et = findViewById<EditText>(R.id.etSearch)
        adapter = VideoAdapter(items) { showActions(it) }
        findViewById<RecyclerView>(R.id.list).apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            adapter = this@MainActivity.adapter
        }
        findViewById<View>(R.id.btnSearch).setOnClickListener { search(et.text.toString()) }
        et.setOnEditorActionListener { _, id, _ ->
            if (id == EditorInfo.IME_ACTION_SEARCH) { search(et.text.toString()); true } else false
        }
        findViewById<View>(R.id.btnSettings).setOnClickListener { showSettings() }
    }

    private fun search(q: String) {
        if (q.isBlank()) return
        status.text = "Searching..."
        thread {
            try {
                val url = "https://www.youtube.com/results?sp=EgIQAQ%253D%253D&search_query=" +
                    URLEncoder.encode(q, "UTF-8")
                val text = decodeHex(get(url))
                val list = parseVideos(text)
                runOnUiThread {
                    items.clear(); items.addAll(list); adapter.notifyDataSetChanged()
                    status.text = if (list.isEmpty()) "No results found" else "${list.size} results"
                }
            } catch (e: Exception) {
                runOnUiThread { status.text = "Error: " + (e.message ?: "unknown").take(120) }
            }
        }
    }

    private fun decodeHex(s: String): String =
        Regex("\\\\x([0-9a-fA-F]{2})").replace(s) { it.groupValues[1].toInt(16).toChar().toString() }

    private fun unescape(s: String): String = try {
        JSONObject("{\"t\":\"" + s + "\"}").getString("t")
    } catch (e: Exception) { s }

    private fun parseVideos(text: String): List<Video> {
        val str = "((?:[^\"\\\\]|\\\\.)*)"
        val idRe = Regex("\"videoRenderer\":\\{\"videoId\":\"([A-Za-z0-9_-]{11})\"")
        val titleRe = Regex("\"title\":\\{\"runs\":\\[\\{\"text\":\"" + str + "\"")
        val ownerRe = Regex("\"ownerText\":\\{\"runs\":\\[\\{\"text\":\"" + str + "\"")
        val ms = idRe.findAll(text).toList()
        val out = mutableListOf<Video>()
        for ((i, m) in ms.withIndex()) {
            val from = m.range.last + 1
            val to = if (i + 1 < ms.size) ms[i + 1].range.first else minOf(text.length, from + 6000)
            if (to <= from) continue
            val chunk = text.substring(from, to)
            val id = m.groupValues[1]
            val t = titleRe.find(chunk)?.groupValues?.get(1) ?: continue
            val o = ownerRe.find(chunk)?.groupValues?.get(1) ?: ""
            if (out.none { it.id == id })
                out.add(Video(id, unescape(t), unescape(o), "https://i.ytimg.com/vi/$id/mqdefault.jpg"))
        }
        return out
    }

    private fun showActions(v: Video) {
        AlertDialog.Builder(this)
            .setTitle(v.title)
            .setItems(arrayOf("Download via GitHub", "Open in YouTube")) { _, which ->
                if (which == 0) dispatchDownload(v) else
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/watch?v=${v.id}")))
            }.show()
    }

    private fun dispatchDownload(v: Video) {
        val repo = prefs.getString("repo", "") ?: ""
        val token = prefs.getString("token", "") ?: ""
        if (repo.isBlank() || token.isBlank()) { toast("Add GitHub repo and token in Settings"); showSettings(); return }
        toast("Sending to GitHub...")
        thread {
            try {
                val c = URL("https://api.github.com/repos/$repo/actions/workflows/download.yml/dispatches")
                    .openConnection() as HttpURLConnection
                c.requestMethod = "POST"
                c.setRequestProperty("Authorization", "Bearer $token")
                c.setRequestProperty("Accept", "application/vnd.github+json")
                c.doOutput = true
                val json = """{"ref":"main","inputs":{"url":"https://www.youtube.com/watch?v=${v.id}"}}"""
                c.outputStream.use { it.write(json.toByteArray()) }
                val code = c.responseCode
                runOnUiThread {
                    if (code == 204) {
                        toast("Download started on GitHub")
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/$repo/actions")))
                    } else toast("GitHub error $code")
                }
            } catch (e: Exception) { runOnUiThread { toast("Error: ${e.message}") } }
        }
    }

    private fun showSettings() {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(48, 24, 48, 0) }
        fun field(hint: String, key: String) = EditText(this).apply {
            this.hint = hint; setText(prefs.getString(key, "")); setSingleLine(); box.addView(this)
        }
        val repo = field("GitHub repo (owner/name)", "repo")
        val token = field("GitHub token (Actions access)", "token")
        AlertDialog.Builder(this).setTitle("Settings").setView(box)
            .setPositiveButton("Save") { _, _ ->
                prefs.edit().putString("repo", repo.text.toString().trim())
                    .putString("token", token.text.toString().trim()).apply()
            }.setNegativeButton("Cancel", null).show()
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    private fun get(u: String): String {
        val c = URL(u).openConnection() as HttpURLConnection
        c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/120.0 Mobile Safari/537.36")
        c.setRequestProperty("Accept-Language", "en-US,en;q=0.9")
        c.setRequestProperty("Cookie", "CONSENT=YES+1; SOCS=CAI")
        c.connectTimeout = 15000; c.readTimeout = 20000
        if (c.responseCode != 200) throw Exception("HTTP ${c.responseCode}")
        return c.inputStream.bufferedReader().readText()
    }
}

class VideoAdapter(private val items: List<Video>, private val onClick: (Video) -> Unit) :
    RecyclerView.Adapter<VideoAdapter.VH>() {
    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val thumb: ImageView = v.findViewById(R.id.thumb)
        val title: TextView = v.findViewById(R.id.title)
        val channel: TextView = v.findViewById(R.id.channel)
    }
    override fun onCreateViewHolder(p: ViewGroup, t: Int) =
        VH(LayoutInflater.from(p.context).inflate(R.layout.item_video, p, false))
    override fun getItemCount() = items.size
    override fun onBindViewHolder(h: VH, i: Int) {
        val v = items[i]
        h.title.text = v.title
        h.channel.text = v.channel
        h.thumb.setImageBitmap(null)
        h.thumb.tag = v.thumb
        thread {
            try {
                val bmp: Bitmap = BitmapFactory.decodeStream(URL(v.thumb).openStream())
                h.thumb.post { if (h.thumb.tag == v.thumb) h.thumb.setImageBitmap(bmp) }
            } catch (_: Exception) {}
        }
        h.itemView.setOnClickListener { onClick(v) }
    }
}
