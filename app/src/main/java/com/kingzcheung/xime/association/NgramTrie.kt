package com.kingzcheung.xime.association

data class TrieNode(
    val children: MutableMap<String, TrieNode> = mutableMapOf(),
    var count: Int = 0,
    var frequency: Float = 0f,
    var prefixCount: Int = 0
)

class NgramTrie {
    private val root = TrieNode()
    
    fun insert(ngram: List<String>, count: Int = 1) {
        require(count > 0)
        if (ngram.isEmpty()) return
        
        var node = root
        var isNewPath = false
        
        for (i in ngram.indices) {
            val token = ngram[i]
            
            if (!node.children.containsKey(token)) {
                isNewPath = true
            }
            
            val nextNode = node.children.getOrPut(token) { TrieNode() }
            
            if (isNewPath) {
                nextNode.prefixCount++
            }
            
            node = nextNode
        }
        
        node.count = Math.addExact(node.count, count)
        updateFrequency(node)
    }
    
    private fun updateFrequency(node: TrieNode) {
        if (node.prefixCount > 0) {
            node.frequency = (node.count.toFloat() / node.prefixCount).coerceIn(0f, 1f)
        }
    }
    
    fun getFrequency(ngram: List<String>): Float {
        if (ngram.isEmpty()) return 0f
        
        var node = root
        
        for (token in ngram.dropLast(1)) {
            node = node.children[token] ?: return 0f
        }
        
        val prefixCount = node.children.values.sumOf { it.count.toLong() }
        if (prefixCount == 0L) return 0f
        
        val lastToken = ngram.last()
        val lastNode = node.children[lastToken] ?: return 0f
        
        val frequency = lastNode.count.toFloat() / prefixCount.toFloat()
        
        return frequency.coerceIn(0f, 1f)
    }

    fun next(prefix: List<String>): List<Pair<String, Float>> {
        var node = root
        for (token in prefix) node = node.children[token] ?: return emptyList()
        val total = node.children.values.sumOf { it.count.toLong() }.toFloat()
        if (total == 0f) return emptyList()
        return node.children.map { (token, child) -> token to child.count / total }
    }

    /** How many continuations were observed after this prefix (0 when never seen). */
    fun observations(prefix: List<String>): Long {
        var node = root
        for (token in prefix) node = node.children[token] ?: return 0L
        return node.children.values.sumOf { it.count.toLong() }
    }

    /**
     * 旧库只存了「智能 → 联」和「能联 → 想」两条三元记录。相邻的两条记录不一定来自同一句，
     * 必须两次以上、第二步至少占四分之三，才允许分出一部分首字概率给整词。
     * 只读两个前缀节点，按两步较少的观测次数封顶，不把推测写入词库。
     */
    internal fun likelySecond(context: String, first: String): Pair<String, Float>? {
        if (context.length != 2 || first.length != 1) return null
        val previous = root.children[context[0].toString()]?.children?.get(context[1].toString()) ?: return null
        val firstCount = previous.children[first]?.count ?: return null
        if (firstCount < 2) return null
        val next = root.children[context[1].toString()]?.children?.get(first)?.children ?: return null
        val best = next.maxByOrNull { it.value.count } ?: return null
        val count = best.value.count
        if (count < 2) return null
        val total = next.values.sumOf { it.count.toLong() }
        if (count * 4L < total * 3L) return null
        return best.key to count.toFloat() / maxOf(total, firstCount.toLong())
    }
    
    fun getAllEntries(): List<Pair<List<String>, Int>> {
        val entries = mutableListOf<Pair<List<String>, Int>>()
        collectEntries(root, emptyList(), entries)
        return entries
    }
    
    private fun collectEntries(
        node: TrieNode,
        path: List<String>,
        entries: MutableList<Pair<List<String>, Int>>
    ) {
        if (node.count > 0) {
            entries.add(path to node.count)
        }
        node.children.forEach { (token, childNode) ->
            collectEntries(childNode, path + token, entries)
        }
    }
    
    fun clear() {
        root.children.clear()
        root.count = 0
        root.frequency = 0f
        root.prefixCount = 0
    }

    /** 精确忘掉一条 n-gram 记录，并清理空分支。 */
    fun remove(ngram: List<String>): Boolean {
        if (ngram.isEmpty()) return false
        val path = ArrayList<Pair<TrieNode, String>>(ngram.size)
        var node = root
        for (token in ngram) {
            val next = node.children[token] ?: return false
            path.add(node to token)
            node = next
        }
        if (node.count <= 0) return false
        node.count = 0
        node.frequency = 0f
        for (i in path.lastIndex downTo 0) {
            val (parent, token) = path[i]
            val child = parent.children[token] ?: break
            if (child.count == 0 && child.children.isEmpty()) {
                parent.children.remove(token)
            } else {
                break
            }
        }
        return true
    }
    
    fun size(): Int {
        var count = 0
        fun countNodes(node: TrieNode) {
            count += node.count
            node.children.values.forEach { countNodes(it) }
        }
        countNodes(root)
        return count
    }
}

/** Prefer the most specific observed context; only back off when it has no observations. */
internal fun predictLearnedContinuation(bigrams: NgramTrie, trigrams: NgramTrie, tokens: List<String>): List<Pair<String, Float>> {
    if (tokens.isEmpty()) return emptyList()
    val longer = if (tokens.size >= 2) trigrams.next(tokens.takeLast(2)) else emptyList()
    return longer.ifEmpty { bigrams.next(tokens.takeLast(1)) }
}
