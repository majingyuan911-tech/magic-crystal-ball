package com.example.mymrapp.content

import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.TransformComponent
import com.pico.spatial.core.math.EulerAngles
import com.pico.spatial.core.math.Vector3
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.random.Random

/**
 * 水晶装饰：Crystal.usdz 里有三颗水晶，用"只保留其中一颗"的方式把它们拆开，
 * 每次摆放独立加载一份，避免依赖 clone 的细节。
 *
 * 摆放规则（按你的要求）：
 * - 底面贴住所在平面：按表面法线把水晶的 +Y 轴对齐法线，再沿法线抬升半个高度
 * - 墙面（法线水平）就是侧躺 90°，地面/桌面（法线朝上）就是直立
 * - 绕法线随机旋转，避免每颗朝向一致
 */
class CrystalDecor(private val assetPath: String = "asset://models/Crystal.usdz") {

    /** 返回加载后的根实体；只保留 candidates[keepIndex] 可见。 */
    private suspend fun loadOne(keepIndex: Int): Pair<Entity, Entity>? =
        withContext(Dispatchers.IO) {
            runCatching { Entity.load(assetPath) }.getOrNull()
        }?.let { root ->
            val candidates = runCatching { collectCandidates(root) }.getOrDefault(emptyList())
            if (candidates.isEmpty()) {
                android.util.Log.i("CRYSTAL", "no candidates")
                return@let null
            }
            val keep = candidates[keepIndex % candidates.size]
            // 只关掉"另外两颗水晶"这一层的兄弟节点，绝不要动 keep 自己的子树
            candidates.forEach { node -> node.enabled = (node === keep) }
            android.util.Log.i(
                "CRYSTAL",
                "candidates=${candidates.size} keep=${keep.getName()} enabled=${candidates.count { it.enabled }}",
            )
            root to keep
        }

    /** 沿单子节点一路下钻，直到某一层出现多个子节点——那一层就是三颗水晶。 */
    private fun collectCandidates(root: Entity): List<Entity> {
        var node: Entity = runCatching { root.findEntity("Meshes") }.getOrNull() ?: root
        var depth = 0
        while (depth < 8) {
            val kids = runCatching { node.getChildren().toList() }.getOrDefault(emptyList())
            android.util.Log.i(
                "CRYSTAL",
                "depth=$depth node=${node.getName()} children=${kids.size} ${kids.map { it.getName() }}",
            )
            if (kids.size >= 2) return kids
            if (kids.isEmpty()) return emptyList()
            node = kids[0]
            depth++
        }
        return emptyList()
    }

    private fun walk(node: Entity, visit: (Entity) -> Unit) {
        visit(node)
        node.getChildren().forEach { walk(it, visit) }
    }

    private fun isAncestorOf(root: Entity, candidate: Entity, target: Entity): Boolean {
        if (candidate === target) return true
        return candidate.getChildren().any { isAncestorOf(root, it, target) }
    }

    /**
     * 成簇摆放：真实水晶很少单独出现，2–3 颗挤在一起、大小各不相同才自然。
     */
    suspend fun placeCluster(
        parent: Entity,
        surfacePoint: Vector3,
        normal: Vector3,
        seed: Int,
    ): Int {
        val rnd = Random(seed)
        val clusterSize = 2 + rnd.nextInt(2) // 2~3 颗
        // 表面内的两个切向量，用来在平面上散开
        val tangent = if (abs(normal.y) > 0.7f) {
            Vector3(1f, 0f, 0f)
        } else {
            Vector3(-normal.z, 0f, normal.x)
        }
        val bitangent = Vector3(
            normal.y * tangent.z - normal.z * tangent.y,
            normal.z * tangent.x - normal.x * tangent.z,
            normal.x * tangent.y - normal.y * tangent.x,
        )
        var placed = 0
        repeat(clusterSize) { i ->
            val spread = 0.06f + rnd.nextFloat() * 0.10f
            val offset = tangent * ((rnd.nextFloat() - 0.5f) * 2f * spread) +
                bitangent * ((rnd.nextFloat() - 0.5f) * 2f * spread)
            // 大小随机：10–34cm
            val height = 0.10f + rnd.nextFloat() * 0.24f
            val ok = place(
                parent = parent,
                surfacePoint = surfacePoint + offset,
                normal = normal,
                targetHeight = height,
                seed = seed + i * 7919,
            )
            if (ok) placed++
        }
        return placed
    }

    /**
     * 在 [parent] 上摆一颗水晶。
     * @param surfacePoint 平面上的落点（世界坐标）
     * @param normal 平面法线（单位向量，指向房间内侧）
     * @param targetHeight 期望高度（米）
     */
    suspend fun place(
        parent: Entity,
        surfacePoint: Vector3,
        normal: Vector3,
        targetHeight: Float,
        seed: Int,
    ): Boolean {
        val rnd = Random(seed)
        val variant = rnd.nextInt(3)
        val loaded = loadOne(variant) ?: return false
        val root = loaded.first
        val keep = loaded.second
        parent.addChild(root)

        val t = root.components[TransformComponent::class.java] ?: return false

        // 先按目标高度缩放（模型原始高度未知，先用包围盒归一化）
        val rawBounds = runCatching { keep.getVisualBounds(null) }.getOrNull()
        val rawHeight = rawBounds?.size?.y ?: 0f
        val scale = if (rawHeight > 1e-4f) targetHeight / rawHeight else 1f
        t.setScaleVector(Vector3(scale, scale, scale))

        // 绕法线随机自转
        val spin = rnd.nextFloat() * 360f
        val euler = eulerForNormal(normal, spin)
        t.setEulerAngles(euler)

        // 旋转 + 缩放后，按"水晶实际包围盒中心"把模型挪到目标落点。
        // 直接 setPosition 不可靠：模型内部节点可能带几米的偏移。
        val b1 = runCatching { keep.getVisualBounds(null) }.getOrNull()
        val halfHeight = ((b1?.size?.y ?: 0f) * 0.5f).coerceAtLeast(0.001f)
        // 稍微陷进表面 20%，避免"浮空"，看起来是长在墙/地上的
        val desired = surfacePoint + normal * (halfHeight * 0.8f)
        val cur = t.position
        if (b1 != null) {
            val delta = desired - b1.center
            t.setPosition(cur + delta)
        } else {
            t.setPosition(desired)
        }

        val finalBounds = runCatching { keep.getVisualBounds(null) }.getOrNull()
        // 材质：提高不透明度、降低粗糙度，让水晶更像实体玻璃而不是半透明碎片
        runCatching {
            walk(keep) { node ->
                val mc = node.components[com.pico.spatial.core.ecs.ModelComponent::class.java]
                mc?.materials?.forEach { m ->
                    (m as? com.pico.spatial.core.ecs.resource.PhysicallyBasedMaterial)?.apply {
                        setOpacity(0.92f)
                        setRoughness(0.08f)
                        setMetallic(0f)
                    }
                }
            }
        }
        android.util.Log.i(
            "CRYSTAL",
            "placed variant=$variant scale=$scale halfH=$halfHeight target=$desired " +
                "finalCenter=${finalBounds?.center} size=${finalBounds?.size}",
        )
        return true
    }

    /** 把局部 +Y 轴转到给定法线；法线基本是轴对齐的，分 6 种情况处理。 */
    private fun eulerForNormal(normal: Vector3, spinDegrees: Float): EulerAngles {
        val ax = abs(normal.x)
        val ay = abs(normal.y)
        val az = abs(normal.z)
        return when {
            // 朝上（地面/桌面）：直立，绕 Y 自转
            ay >= ax && ay >= az && normal.y > 0f -> EulerAngles(0f, spinDegrees, 0f)
            // 朝下（天花板）：倒挂
            ay >= ax && ay >= az -> EulerAngles(180f, spinDegrees, 0f)
            // 墙：绕 X 或 Z 侧躺 90°，再绕法线自转
            ax >= az -> if (normal.x > 0f) {
                EulerAngles(0f, 0f, -90f + spinDegrees * 0f)
            } else {
                EulerAngles(0f, 0f, 90f)
            }
            else -> if (normal.z > 0f) {
                EulerAngles(-90f, 0f, 0f)
            } else {
                EulerAngles(90f, 0f, 0f)
            }
        }
    }
}
