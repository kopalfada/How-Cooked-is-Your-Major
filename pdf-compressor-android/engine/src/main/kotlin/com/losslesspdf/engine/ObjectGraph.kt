package com.losslesspdf.engine

import org.apache.pdfbox.cos.COSArray
import org.apache.pdfbox.cos.COSBase
import org.apache.pdfbox.cos.COSBoolean
import org.apache.pdfbox.cos.COSDictionary
import org.apache.pdfbox.cos.COSFloat
import org.apache.pdfbox.cos.COSInteger
import org.apache.pdfbox.cos.COSName
import org.apache.pdfbox.cos.COSNull
import org.apache.pdfbox.cos.COSObject
import org.apache.pdfbox.cos.COSObjectKey
import org.apache.pdfbox.cos.COSStream
import org.apache.pdfbox.cos.COSString
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Collections
import java.util.IdentityHashMap

/**
 * Everything reachable from the trailer's /Root and /Info. Objects that are not reachable are
 * garbage (old revisions, orphans) and are dropped when the file is written.
 */
internal class ObjectGraph private constructor() {
    /** Reachable indirect objects. */
    val objects = LinkedHashMap<COSObjectKey, COSObject>()

    /** Every reachable dictionary (including stream dictionaries) and array. */
    val containers = ArrayList<COSBase>()

    companion object {
        fun build(trailer: COSDictionary, cancel: CancellationSignal?): ObjectGraph {
            val graph = ObjectGraph()
            val seen: MutableSet<COSBase> = Collections.newSetFromMap(IdentityHashMap())
            val stack = ArrayDeque<COSBase>()
            trailer.getItem(COSName.ROOT)?.let { stack.addLast(it) }
            trailer.getItem(COSName.INFO)?.let { stack.addLast(it) }
            var steps = 0
            while (stack.isNotEmpty()) {
                if (++steps and 0xFFFF == 0 && cancel?.isCancelled() == true) throw CompressionCancelledException()
                when (val item = stack.removeLast()) {
                    is COSObject -> {
                        val key = item.key ?: continue
                        if (graph.objects.containsKey(key)) continue
                        graph.objects[key] = item
                        item.getObject()?.let { stack.addLast(it) }
                    }
                    is COSDictionary -> {
                        if (!seen.add(item)) continue
                        graph.containers.add(item)
                        for (value in item.values) if (value != null) stack.addLast(value)
                    }
                    is COSArray -> {
                        if (!seen.add(item)) continue
                        graph.containers.add(item)
                        for (i in 0 until item.size()) item.get(i)?.let { stack.addLast(it) }
                    }
                    else -> Unit
                }
            }
            return graph
        }
    }
}

/**
 * Finds indirect objects with identical content and makes every reference point at one copy.
 *
 * Candidates are all streams (images, fonts, form XObjects, ICC profiles, ...) plus
 * dictionaries whose identity carries no meaning: fonts, font descriptors, graphics states and
 * encodings, and the width arrays of fonts. Pages, annotations, form fields, optional content
 * groups, outline items, structure elements and the like are never merged, because PDF
 * semantics depend on them being distinct objects.
 *
 * Equality is decided by SHA-256 over a canonical serialization (stream data included), with
 * references expressed through the already merged objects, so the merging propagates upward
 * (e.g. two fonts become equal once their embedded font files have been merged).
 */
internal class Deduplicator(private val cancel: CancellationSignal?) {
    private val digests = IdentityHashMap<COSStream, ByteArray>()

    fun invalidate(stream: COSStream) {
        digests.remove(stream)
    }

    /** Returns the number of objects that were merged away. */
    fun run(graph: ObjectGraph): Int {
        val fontArrays = HashSet<COSObjectKey>()
        for (obj in graph.objects.values) {
            val base = obj.getObject()
            if (base is COSDictionary && base !is COSStream && base.getCOSName(COSName.TYPE) == COSName.FONT) {
                for (k in FONT_ARRAY_KEYS) (base.getItem(k) as? COSObject)?.key?.let { fontArrays.add(it) }
            }
        }
        val candidates = ArrayList<Pair<COSObjectKey, COSBase>>()
        val streamLengthCounts = HashMap<Long, Int>()
        for ((key, obj) in graph.objects) {
            when (val base = obj.getObject()) {
                is COSStream -> {
                    candidates.add(key to base)
                    streamLengthCounts.merge(base.length, 1, Int::plus)
                }
                is COSDictionary -> if (base.getCOSName(COSName.TYPE) in MERGEABLE_TYPES) candidates.add(key to base)
                is COSArray -> if (key in fontArrays) candidates.add(key to base)
                else -> Unit
            }
        }
        // A stream whose raw length is unique cannot have a twin; skip hashing its data.
        candidates.removeAll { (_, base) -> base is COSStream && streamLengthCounts[base.length] == 1 }
        if (candidates.size < 2) return 0
        candidates.sortWith(compareBy<Pair<COSObjectKey, COSBase>> { it.first.number }.thenBy { it.first.generation })

        val mapping = HashMap<COSObjectKey, COSObjectKey>()
        for (round in 0 until 8) {
            val firstBySignature = HashMap<ByteBuffer, COSObjectKey>()
            var changed = false
            for ((key, base) in candidates) {
                if (cancel?.isCancelled() == true) throw CompressionCancelledException()
                if (key in mapping) continue
                val signature = try {
                    signature(base, mapping)
                } catch (e: IllegalStateException) {
                    null // unusual structure: never merge it
                } ?: continue
                val canonical = firstBySignature.putIfAbsent(signature, key)
                if (canonical != null && canonical != key) {
                    mapping[key] = canonical
                    changed = true
                }
            }
            if (!changed) break
        }
        if (mapping.isEmpty()) return 0

        for (container in graph.containers) {
            when (container) {
                is COSDictionary -> {
                    var replacements: MutableList<Pair<COSName, COSObject>>? = null
                    for ((name, value) in container.entrySet()) {
                        val target = replacement(value, mapping, graph) ?: continue
                        if (replacements == null) replacements = ArrayList()
                        replacements.add(name to target)
                    }
                    replacements?.forEach { (name, target) -> container.setItem(name, target) }
                }
                is COSArray -> for (i in 0 until container.size()) {
                    replacement(container.get(i), mapping, graph)?.let { container.set(i, it) }
                }
                else -> Unit
            }
        }
        return mapping.size
    }

    private fun canonical(key: COSObjectKey, mapping: Map<COSObjectKey, COSObjectKey>): COSObjectKey {
        var k = key
        var guard = 0
        while (true) {
            val next = mapping[k] ?: return k
            k = next
            if (++guard > 64) return k
        }
    }

    private fun replacement(value: COSBase?, mapping: Map<COSObjectKey, COSObjectKey>, graph: ObjectGraph): COSObject? {
        if (value !is COSObject) return null
        val key = value.key ?: return null
        if (key !in mapping) return null
        return graph.objects[canonical(key, mapping)]
    }

    private fun signature(base: COSBase, mapping: Map<COSObjectKey, COSObjectKey>): ByteBuffer? {
        val md = MessageDigest.getInstance("SHA-256")
        val writer = SignatureWriter(md, mapping)
        if (base is COSStream) {
            md.update('S'.code.toByte())
            writer.dictionary(base, skipLength = true)
            md.update(streamDigest(base) ?: return null)
        } else {
            writer.value(base, 0)
        }
        return ByteBuffer.wrap(md.digest())
    }

    private fun streamDigest(stream: COSStream): ByteArray? {
        digests[stream]?.let { return it }
        val md = MessageDigest.getInstance("SHA-256")
        try {
            stream.createRawInputStream().use { input ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    md.update(buf, 0, n)
                }
            }
        } catch (e: java.io.IOException) {
            return null
        }
        return md.digest().also { digests[stream] = it }
    }

    private inner class SignatureWriter(private val md: MessageDigest, private val mapping: Map<COSObjectKey, COSObjectKey>) {
        private val longBuf = ByteBuffer.allocate(8)

        private fun tag(c: Char) = md.update(c.code.toByte())

        private fun long(v: Long) {
            longBuf.clear()
            longBuf.putLong(v)
            md.update(longBuf.array())
        }

        private fun bytes(b: ByteArray) {
            long(b.size.toLong())
            md.update(b)
        }

        fun dictionary(dict: COSDictionary, skipLength: Boolean, depth: Int = 0) {
            val entries = dict.entrySet()
                .filter { !(skipLength && it.key == COSName.LENGTH) }
                .sortedBy { it.key.name }
            tag('D')
            long(entries.size.toLong())
            for ((name, value) in entries) {
                bytes(name.name.toByteArray(Charsets.UTF_8))
                value(value, depth + 1)
            }
        }

        fun value(v: COSBase?, depth: Int) {
            if (depth > 100) throw IllegalStateException("Object nesting too deep")
            when (v) {
                null, is COSNull -> tag('n')
                is COSObject -> {
                    val key = v.key
                    if (key == null) {
                        value(v.getObject(), depth + 1)
                    } else {
                        val c = canonical(key, mapping)
                        tag('R')
                        long(c.number)
                        long(c.generation.toLong())
                    }
                }
                is COSBoolean -> tag(if (v.value) 't' else 'f')
                is COSInteger -> { tag('i'); long(v.longValue()) }
                is COSFloat -> { tag('r'); long(java.lang.Float.floatToIntBits(v.floatValue()).toLong()) }
                is COSName -> { tag('/'); bytes(v.name.toByteArray(Charsets.UTF_8)) }
                is COSString -> { tag('s'); bytes(v.bytes) }
                is COSArray -> {
                    tag('A')
                    long(v.size().toLong())
                    for (i in 0 until v.size()) value(v.get(i), depth + 1)
                }
                is COSStream -> throw IllegalStateException("Direct stream")
                is COSDictionary -> dictionary(v, skipLength = false, depth = depth)
                else -> { tag('?'); bytes(v.toString().toByteArray()) }
            }
        }
    }

    companion object {
        private val MERGEABLE_TYPES = setOf(COSName.FONT, COSName.FONT_DESC, COSName.EXT_G_STATE, COSName.ENCODING)
        private val FONT_ARRAY_KEYS = listOf(COSName.WIDTHS, COSName.W, COSName.W2)
    }
}
