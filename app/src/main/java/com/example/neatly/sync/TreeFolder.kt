package com.example.neatly.sync

import android.content.ContentResolver
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import java.io.IOException
import java.io.SyncFailedException

/**
 * A folder the person picked, which Android only lets Neatly reach through its documents system. Every
 * lookup there is slow, so what's in each folder is remembered until [folders] is next called, which is
 * how every sync starts.
 */
class TreeFolder(private val resolver: ContentResolver, private val tree: Uri) : SyncFolder {
    private class Item(val id: String, val isFolder: Boolean, val size: Long, val modified: Long)
    private val known = HashMap<String, MutableMap<String, Item>>()

    private fun uri(id: String) = DocumentsContract.buildDocumentUriUsingTree(tree, id)

    /** Providers report a missing folder or a withdrawn permission in several ways. To sync they're all the same. */
    private fun <T> safely(work: () -> T): T = try { work() } catch (e: SecurityException) { throw IOException("Neatly may no longer open the folder", e) }
        catch (e: IllegalArgumentException) { throw IOException("The folder changed", e) } catch (e: IllegalStateException) { throw IOException("The folder can't be read", e) }

    override val exists get() = try {
        safely { resolver.query(uri(DocumentsContract.getTreeDocumentId(tree)), arrayOf(Document.COLUMN_DOCUMENT_ID), null, null, null)?.use { it.moveToFirst() } ?: false }
    } catch (e: IOException) { false }

    /** What's in a folder, or null if there's no such folder. "" is the folder that was picked. */
    private fun inside(path: String): MutableMap<String, Item>? = known[path] ?: run {
        val id = if (path.isEmpty()) DocumentsContract.getTreeDocumentId(tree) else find(path)?.takeIf { it.isFolder }?.id ?: return null
        val items = HashMap<String, Item>()
        val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED)
        safely {
            resolver.query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, id), columns, null, null, null)?.use { c ->
                while (c.moveToNext()) items[c.getString(1) ?: continue] = Item(c.getString(0), c.getString(2) == Document.MIME_TYPE_DIR, c.getLong(3), c.getLong(4))
            } ?: throw IOException("The folder can't be read")
        }
        known[path] = items
        items
    }

    private fun find(path: String): Item? = inside(path.substringBeforeLast('/', ""))?.get(path.substringAfterLast('/'))

    override fun folders(): List<String> {
        known.clear()
        return inside("")!!.filterValues { it.isFolder }.keys.toList()
    }

    override fun files(folder: String) = inside(folder).orEmpty().filterValues { !it.isFolder }.map { (name, f) -> FileEntry(name, f.size, f.modified) }

    override fun read(path: String, max: Int): ByteArray? {
        val file = find(path)?.takeIf { !it.isFolder && it.size <= max } ?: return null
        return safely { resolver.openInputStream(uri(file.id))?.use { it.readNBytes(max + 1) } }?.takeIf { it.size <= max }
    }

    private fun create(path: String, type: String): Item {
        val parent = path.substringBeforeLast('/', "")
        val into = if (parent.isEmpty()) DocumentsContract.getTreeDocumentId(tree) else (find(parent) ?: create(parent, Document.MIME_TYPE_DIR)).id
        val name = path.substringAfterLast('/')
        val made = safely { DocumentsContract.createDocument(resolver, uri(into), type, name) } ?: throw IOException("Couldn't make a file in the folder")
        val item = Item(DocumentsContract.getDocumentId(made), type == Document.MIME_TYPE_DIR, 0, 0)
        inside(parent)?.put(name, item)
        if (item.isFolder) known[path] = HashMap()
        return item
    }

    /**
     * Files can't be swapped in whole here, so one can be left cut short. That's safe: readers notice and
     * wait for the rest, and [Syncer] writes it again because it was never told this one was done.
     */
    override fun write(path: String, data: ByteArray) {
        val file = find(path) ?: create(path, "application/octet-stream")
        safely {
            val to = resolver.openFileDescriptor(uri(file.id), "wt") ?: throw IOException("Couldn't write in the folder")
            ParcelFileDescriptor.AutoCloseOutputStream(to).use {
                it.write(data)
                try { it.fd.sync() } catch (e: SyncFailedException) { /* Not every kind of storage can. */ }
            }
        }
    }

    override fun delete(path: String) {
        val file = find(path) ?: return
        if (!safely { DocumentsContract.deleteDocument(resolver, uri(file.id)) }) throw IOException("Couldn't delete a file")
        inside(path.substringBeforeLast('/', ""))?.remove(path.substringAfterLast('/'))
        known.remove(path)
    }
}
