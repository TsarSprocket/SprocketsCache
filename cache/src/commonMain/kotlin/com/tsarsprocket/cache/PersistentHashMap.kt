package com.tsarsprocket.cache

private const val BITS = 5
private const val WIDTH = 1 shl BITS
private const val MASK = WIDTH - 1

/**
 * Mixes a `hashCode()` (the murmur3 32-bit finalizer, a bijection on `Int`) so that every bit of the
 * result depends on every bit of the input. Poor hash codes (small consecutive integers, values
 * that differ only in high bits, ...) are thereby spread evenly over both the low bits, which the
 * trie consumes first, and the high bits, which select the shard.
 *
 * Callers compute it once per operation and pass it to the map functions, so `hashCode()` of a key
 * is called only once.
 */
internal fun spreadHash(hashCode: Int): Int {
    var h = hashCode
    h = h xor (h ushr 16)
    h *= -2048144789 // 0x85ebca6b
    h = h xor (h ushr 13)
    h *= -1028477387 // 0xc2b2ae35
    h = h xor (h ushr 16)
    return h
}

/**
 * Immutable hash map with structural sharing (a hash array trie). `put` and `remove` return a new
 * map and copy only the nodes along one path (O(log32 N)); the receiver is never modified, so an
 * instance can be shared freely between threads. Keys are compared with `equals`; every operation
 * takes the key's already mixed hash (see [spreadHash]), which must be the same for the same key.
 */
internal class PersistentHashMap<K : Any, V : Any> private constructor(
    private val root: Node<K, V>?,
) {

    constructor() : this(null)

    fun get(key: K, hash: Int): V? = root?.find(hash, key, 0)

    fun put(key: K, hash: Int, value: V): PersistentHashMap<K, V> {
        val current = root
        return PersistentHashMap(
            if(current == null) Node.Leaf(hash, key, value) else current.put(hash, key, value, 0)
        )
    }

    fun remove(key: K, hash: Int): PersistentHashMap<K, V> {
        val current = root ?: return this
        val updated = current.remove(hash, key, 0)
        return if(updated === current) this else PersistentHashMap(updated)
    }
}

private sealed class Node<K : Any, V : Any> {

    abstract fun find(hash: Int, key: K, shift: Int): V?

    abstract fun put(hash: Int, key: K, value: V, shift: Int): Node<K, V>

    /** Returns this node if [key] is absent, `null` if the node becomes empty, or the updated node. */
    abstract fun remove(hash: Int, key: K, shift: Int): Node<K, V>?

    /** A single entry. */
    class Leaf<K : Any, V : Any>(val hash: Int, val key: K, val value: V) : Node<K, V>() {

        override fun find(hash: Int, key: K, shift: Int): V? =
            if(hash == this.hash && key == this.key) value else null

        override fun put(hash: Int, key: K, value: V, shift: Int): Node<K, V> {
            val added = Leaf(hash, key, value)
            return when {
                hash != this.hash -> merge(this, this.hash, added, hash, shift)
                key == this.key -> added
                else -> Collision(hash, listOf(this, added))
            }
        }

        override fun remove(hash: Int, key: K, shift: Int): Node<K, V>? =
            if(hash == this.hash && key == this.key) null else this
    }

    /** Two or more entries whose keys have exactly the same (spread) hash. */
    class Collision<K : Any, V : Any>(val hash: Int, val leaves: List<Leaf<K, V>>) : Node<K, V>() {

        override fun find(hash: Int, key: K, shift: Int): V? =
            if(hash != this.hash) null else leaves.firstOrNull { it.key == key }?.value

        override fun put(hash: Int, key: K, value: V, shift: Int): Node<K, V> {
            val added = Leaf(hash, key, value)
            if(hash != this.hash) return merge(this, this.hash, added, hash, shift)
            val index = leaves.indexOfFirst { it.key == key }
            return if(index < 0) {
                Collision(hash, leaves + added)
            } else {
                Collision(hash, leaves.mapIndexed { i, leaf -> if(i == index) added else leaf })
            }
        }

        override fun remove(hash: Int, key: K, shift: Int): Node<K, V>? {
            if(hash != this.hash) return this
            val index = leaves.indexOfFirst { it.key == key }
            if(index < 0) return this
            val rest = leaves.filterIndexed { i, _ -> i != index }
            return if(rest.size == 1) rest[0] else Collision(hash, rest)
        }
    }

    /** [WIDTH]-way branch; the children are indexed by [BITS] bits of the hash at the node's depth. */
    class Branch<K : Any, V : Any>(val children: Array<Node<K, V>?>) : Node<K, V>() {

        override fun find(hash: Int, key: K, shift: Int): V? =
            children[(hash ushr shift) and MASK]?.find(hash, key, shift + BITS)

        override fun put(hash: Int, key: K, value: V, shift: Int): Node<K, V> {
            val index = (hash ushr shift) and MASK
            val child = children[index]
            val copy = children.copyOf()
            copy[index] = child?.put(hash, key, value, shift + BITS) ?: Leaf(hash, key, value)
            return Branch(copy)
        }

        override fun remove(hash: Int, key: K, shift: Int): Node<K, V>? {
            val index = (hash ushr shift) and MASK
            val child = children[index] ?: return this
            val updated = child.remove(hash, key, shift + BITS)
            if(updated === child) return this
            val copy = children.copyOf()
            copy[index] = updated
            val remaining = copy.filterNotNull()
            return when {
                remaining.isEmpty() -> null
                // a lone leaf/collision is found by its full hash wherever it sits, so it can move up
                remaining.size == 1 && remaining[0] !is Branch -> remaining[0]
                else -> Branch(copy)
            }
        }
    }

    companion object {
        /** Builds the branch chain that separates two nodes with different hashes, starting at [shift]. */
        fun <K : Any, V : Any> merge(
            first: Node<K, V>,
            firstHash: Int,
            second: Node<K, V>,
            secondHash: Int,
            shift: Int,
        ): Node<K, V> {
            val children = arrayOfNulls<Node<K, V>>(WIDTH)
            val firstIndex = (firstHash ushr shift) and MASK
            val secondIndex = (secondHash ushr shift) and MASK
            if(firstIndex == secondIndex) {
                children[firstIndex] = merge(first, firstHash, second, secondHash, shift + BITS)
            } else {
                children[firstIndex] = first
                children[secondIndex] = second
            }
            return Branch(children)
        }
    }
}
