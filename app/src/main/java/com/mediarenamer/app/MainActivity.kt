package com.mediarenamer.app
import android.app.Activity
import android.os.Bundle
import android.content.Intent
import android.provider.OpenableColumns
import android.widget.*
class MainActivity : Activity() {
    private lateinit var results: TextView
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val layout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(24,48,24,24) }
        layout.addView(TextView(this).apply { text = "MediaRenamer — identification preview"; textSize = 22f })
        layout.addView(Button(this).apply { text = "Select media files"; setOnClickListener {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply { type = "video/*"; addCategory(Intent.CATEGORY_OPENABLE); putExtra(Intent.EXTRA_ALLOW_MULTIPLE,true) }, 1)
        } })
        results = TextView(this).apply { text = "No files modified. Select files to inspect filename hints." }
        layout.addView(ScrollView(this).apply { addView(results) })
        setContentView(layout)
    }
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode,resultCode,data)
        if(requestCode != 1 || resultCode != RESULT_OK || data == null) return
        val uris = data.clipData?.let { c -> (0 until c.itemCount).map { c.getItemAt(it).uri } } ?: listOfNotNull(data.data)
        results.text = uris.joinToString("\n\n") { uri ->
            val name = contentResolver.query(uri,arrayOf(OpenableColumns.DISPLAY_NAME),null,null,null)?.use { if(it.moveToFirst()) it.getString(0) else null } ?: "Unknown"
            val hint = FilenameParser.parse(name)
            "$name\nTitle hint: ${hint.title}\nSeason: ${hint.season ?: "-"} Episode: ${hint.episode ?: "-"} Year: ${hint.year ?: "-"}"
        }
    }
}
