// © 2026 Khaled Idrees (خالد ادريس) · https://khaledidrees.com · SPDX-License-Identifier: GPL-3.0-only
package com.khaled.dalw.ui

import com.khaled.dalw.core.Part
import com.khaled.dalw.core.extOf
import com.khaled.dalw.core.kindOf
import com.khaled.dalw.core.magnetIn
import com.khaled.dalw.data.TORRENT_FILE
import com.khaled.dalw.core.Entry
import com.khaled.dalw.core.Item
import com.khaled.dalw.core.Kind
import com.khaled.dalw.core.Pic
import com.khaled.dalw.core.Plan
import com.khaled.dalw.core.Trouble
import com.khaled.dalw.core.hostOf
import com.khaled.dalw.core.linksIn
import com.khaled.dalw.data.Analyzer
import com.khaled.dalw.data.Downloads
import com.khaled.dalw.data.Failed
import com.khaled.dalw.data.Found
import com.khaled.dalw.data.searchUrl
import com.khaled.dalw.data.Sniffed
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

sealed interface AddState {
    data object Closed : AddState
    data class Typing(val text: String) : AddState
    data class Looking(val url: String) : AddState
    class Ready(val found: Found) : AddState
    data class Batch(val urls: List<String>) : AddState
    data class Trouble(val url: String, val trouble: com.khaled.dalw.core.Trouble) : AddState
}

/** من رابط إلى تنزيل: فحص ثم اختيار ثم إضافة إلى الطابور. تعيد دوال الإضافة عدد ما أُضيف. */
class AddFlow(private val analyzer: Analyzer, private val downloads: Downloads, private val scope: CoroutineScope, private val small: () -> Boolean) {
    private val now = MutableStateFlow<AddState>(AddState.Closed)
    val state: StateFlow<AddState> = now
    private var job: Job? = null

    fun close() {
        job?.cancel()
        now.value = AddState.Closed
    }

    /** نص من الحافظة أو المشاركة: رابط واحد يُفحص، وعدة روابط تُضاف دفعة، ولا رابط يفتح خانة الكتابة. */
    fun submit(text: String, sniffed: List<Sniffed> = emptyList(), referer: String? = null) {
        // رابط magnet وملف التورنت المنسوخ من الهاتف ليسا رابطي ويب.
        val torrent = magnetIn(text) ?: text.takeIf { it.startsWith(TORRENT_FILE) }
        val links = linksIn(text)
        job?.cancel()
        when {
            torrent != null -> look(torrent, emptyList(), null)
            links.isEmpty() -> now.value = AddState.Typing("")
            links.size > 1 -> now.value = AddState.Batch(links)
            else -> look(links[0], sniffed, referer)
        }
    }

    /** كلمات بدل رابط: بحث في يوتيوب ثم اختيار من النتائج. */
    fun search(words: String) {
        job?.cancel()
        look(searchUrl(words), emptyList(), null)
    }

    private fun look(url: String, sniffed: List<Sniffed>, referer: String?) {
        now.value = AddState.Looking(url)
        job = scope.launch {
            now.value = try {
                AddState.Ready(analyzer.analyze(url, sniffed, referer) { now.value = AddState.Ready(it) })
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AddState.Trouble(url, (e as? Failed)?.trouble ?: if (e is com.khaled.dalw.data.Quota) Trouble.QUOTA else Trouble.UNKNOWN)
            }
        }
    }

    fun media(f: Found, res: Int, audio: Boolean, mp3: Int, sub: String?): Int {
        val info = f.media ?: return 0
        downloads.add { id ->
            Item(
                id, f.url, info.title, if (audio) Kind.AUDIO else Kind.VIDEO, Plan.Media(res, audio, mp3, sub, f.referer, small = small()),
                hostOf(f.url), info.thumb, duration = info.duration.toInt(),
            )
        }
        return 1
    }

    fun entries(f: Found, picks: List<Entry>, res: Int, audio: Boolean): Int {
        picks.forEach { e ->
            downloads.add { id ->
                val kind = if (audio) Kind.AUDIO else Kind.VIDEO
                val plan = Plan.Media(res, audio, if (audio) 192 else 0, null, f.referer, e.pick, small())
                when {
                    e.direct.isNotEmpty() -> {
                        val name = if (e.direct.size == 1) "${e.title}.${if (e.direct[0].video) "mp4" else "jpg"}" else null
                        Item(
                            id, e.url, e.title, if (e.direct.all { it.video }) Kind.VIDEO else Kind.IMAGE,
                            Plan.Direct(e.direct.map { it.url }, analyzer.headers(), name), hostOf(e.url), e.thumb,
                        )
                    }
                    // بلا عنوان: يُفتح المنشور وقت التنزيل فنعرف ما فيه.
                    e.later -> Item(id, e.url, "", kind, plan, hostOf(e.url), e.thumb, shown = e.title)
                    else -> Item(id, e.url, e.title, kind, plan, hostOf(e.url), e.thumb, duration = e.duration)
                }
            }
        }
        return picks.size
    }

    fun batch(urls: List<String>, res: Int, audio: Boolean): Int {
        urls.forEach { u ->
            downloads.add { id -> Item(id, u, "", if (audio) Kind.AUDIO else Kind.VIDEO, Plan.Media(res, audio, if (audio) 192 else 0, small = small()), hostOf(u)) }
        }
        return urls.size
    }

    fun file(f: Found): Int {
        val file = f.file ?: return 0
        downloads.add { id ->
            Item(id, file.url, file.name, file.kind, Plan.Direct(listOf(file.url), analyzer.headers(f.referer), file.name), hostOf(file.url), file.url.takeIf { file.kind == Kind.IMAGE }, size = maxOf(file.size, 0))
        }
        return 1
    }

    fun bundle(f: Found, picks: List<Part>): Int {
        val bundle = f.bundle ?: return 0
        if (picks.isEmpty()) return 0
        if (bundle.torrent.isNotEmpty()) {
            val name = picks.singleOrNull()?.name ?: bundle.title
            downloads.add { id ->
                val address = if (f.url.startsWith(TORRENT_FILE)) "$TORRENT_FILE${bundle.title}" else f.url
                Item(id, address, name, picks.singleOrNull()?.let { kindOf(extOf(it.name)) } ?: Kind.FILE, Plan.Torrent(bundle.torrent, picks.map { it.index }), "Torrent", size = picks.sumOf { it.size })
            }
            return 1
        }
        picks.forEach { p ->
            downloads.add { id -> Item(id, bundle.mega, p.name, kindOf(extOf(p.name)), Plan.Mega(bundle.mega, p.id), "MEGA", size = p.size) }
        }
        return picks.size
    }

    fun pics(f: Found, picks: List<Pic>): Int {
        val album = f.album ?: return 0
        if (picks.isEmpty()) return 0
        val title = album.title.ifBlank { f.media?.title ?: "" }.ifBlank { hostOf(f.url) }
        val thumb = picks.firstNotNullOfOrNull { it.preview }
        if (!album.direct) {
            val all = picks.size == album.pics.size
            downloads.add { id ->
                Item(id, f.url, title, kindOf(picks), Plan.Gallery(if (all) emptyList() else picks.map { it.index }, picks.size), hostOf(f.url), thumb)
            }
            return 1
        }
        // البث المجزأ يحتاج محرك الفيديو، والباقي روابط مباشرة.
        val (streams, files) = picks.partition { it.ext == "m3u8" || it.ext == "mpd" }
        streams.forEach { s -> downloads.add { id -> Item(id, s.url, title, Kind.VIDEO, Plan.Media(referer = s.referer), hostOf(f.url)) } }
        if (files.isNotEmpty()) {
            val name = if (files.size == 1) "${files[0].name.ifBlank { title }}.${files[0].ext}" else null
            downloads.add { id ->
                Item(id, f.url, name ?: title, kindOf(files), Plan.Direct(files.map { it.url }, analyzer.headers(files[0].referer), name), hostOf(f.url), thumb)
            }
        }
        return streams.size + if (files.isEmpty()) 0 else 1
    }

    private fun kindOf(pics: List<Pic>): Kind = pics.map { it.kind }.distinct().let { if (Kind.IMAGE in it) Kind.IMAGE else it.first() }
}
