package com.example.mymrapp.content

import com.pico.spatial.core.ecs.Component
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.LoadType
import com.pico.spatial.core.ecs.ModelEntity
import com.pico.spatial.core.ecs.ParticleComponent
import com.pico.spatial.core.ecs.particle.ParticleBlendingMode
import com.pico.spatial.core.ecs.particle.ParticleColorVaryingProperty
import com.pico.spatial.core.ecs.particle.ParticleVaryingPropertyType
import com.pico.spatial.core.ecs.TransformComponent
import com.pico.spatial.core.ecs.resource.BlendingMode
import com.pico.spatial.core.ecs.resource.Material
import com.pico.spatial.core.ecs.resource.MeshResource
import com.pico.spatial.core.ecs.resource.PhysicallyBasedMaterial
import com.pico.spatial.core.ecs.resource.TextureResource
import com.pico.spatial.core.math.Color4
import com.pico.spatial.core.math.EulerAngles
import com.pico.spatial.core.math.Vector3
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/** 按类型挂组件（本文件的私有辅助，避免和其他文件里的同名扩展冲突）。 */
private inline fun <reified T : Component> Entity.setComponentLocal(component: T) {
    components[T::class.java] = component
}

/** 魔法色板：冰蓝 / 品红 / 翠绿 / 琥珀 / 紫罗兰 / 珊瑚 */val MAGIC_PALETTE = listOf(
    Color4(0.36f, 0.86f, 1.00f, 1f),
    Color4(1.00f, 0.36f, 0.76f, 1f),
    Color4(0.52f, 1.00f, 0.58f, 1f),
    Color4(1.00f, 0.74f, 0.26f, 1f),
    Color4(0.70f, 0.46f, 1.00f, 1f),
    Color4(1.00f, 0.46f, 0.36f, 1f),
)

/** 半透明玻璃材质：魔法球与水晶共用，靠透明度+自发光读出"玻璃感"。 */
fun glassMaterial(color: Color4, opacity: Float): Material =
    PhysicallyBasedMaterial.create(BlendingMode.TRANSPARENT).apply {
        setBaseColor(Color4(color.red, color.green, color.blue, opacity))
        setOpacity(opacity)
        setEmissiveColor(Color4(color.red * 0.45f, color.green * 0.45f, color.blue * 0.45f, 1f))
        setRoughness(0.08f)
        setMetallic(0f)
    }

/**
 * 空气里的魔法尘埃：每一颗都是独立可控的发光点（加法混合 + 纯自发光，无贴图）。
 * 相比内置粒子系统的优势：逐颗控制位置/大小/亮度，才能做"呼吸"和"被手吹走"。
 * - 分布用黄金角螺旋铺开，避免聚成一坨
 * - 呼吸：尺寸与自发光强度按正弦起伏，每颗相位不同
 * - 漂浮：低频随机游走 + 阻尼
 * - 气流：手掌附近沿外法向推开，离开后慢慢停住
 */
class AmbientMagic(
    private val count: Int = 26,
    private val innerRadius: Float = 0.9f,
    private val outerRadius: Float = 3.0f,
) {
    val root = Entity()
    var cameraEntity: Entity? = null

    private class Dot(
        val entity: Entity,
        val material: PhysicallyBasedMaterial,
        val color: Color4,
        var pos: Vector3,
        var vel: Vector3,
        val phase: Float,
        val pulseSpeed: Float,
        val baseScale: Float,
    )

    private val dots = ArrayList<Dot>(count)
    private var lastCenter: Vector3? = null
    private val rnd = Random(2026)

    fun build() {
        if (dots.isNotEmpty()) return
        val unitSphere = MeshResource.createSphere(1f)
        repeat(count) { i ->
            val color = MAGIC_PALETTE[i % MAGIC_PALETTE.size]
            val material = PhysicallyBasedMaterial.create(BlendingMode.ADD).apply {
                setBaseColor(Color4(color.red * 0.25f, color.green * 0.25f, color.blue * 0.25f, 1f))
                setEmissiveColor(Color4(color.red, color.green, color.blue, 1f))
                setRoughness(1f)
                setMetallic(0f)
            }
            val entity = ModelEntity(unitSphere, material).apply { setName("dust_dot_$i") }
            val baseScale = 0.008f + rnd.nextFloat() * 0.008f
            entity.components[TransformComponent::class.java]?.setScaleVector(
                Vector3(baseScale, baseScale, baseScale),
            )
            root.addChild(entity)
            dots.add(
                Dot(
                    entity = entity,
                    material = material,
                    color = color,
                    pos = Vector3(0f, 1.5f, 0f),
                    vel = Vector3(0f, 0f, 0f),
                    phase = rnd.nextFloat() * 2f * PI.toFloat(),
                    pulseSpeed = 0.5f + rnd.nextFloat() * 1.2f,
                    baseScale = baseScale,
                ),
            )
        }
        android.util.Log.i("MRBALL", "ambient dust dots=${dots.size}")
    }

    /** 人移动超过阈值就重新在身周 0.9–3.0m 撒一遍，旧的直接复用（不新增实体）。 */
    private fun reseed(center: Vector3) {
        for (d in dots) {
            // 球面均匀采样，避免出现"某个方向没有光点"
            val u = rnd.nextFloat() * 2f - 1f
            val theta = rnd.nextFloat() * 2f * PI.toFloat()
            val rr = kotlin.math.sqrt(1f - u * u)
            val dir = Vector3(rr * cos(theta), u, rr * sin(theta))
            // 半径按平方分布，靠近身体的多一些
            val t = rnd.nextFloat()
            val radius = innerRadius + (outerRadius - innerRadius) * (t * t)
            val p = Vector3(
                center.x + dir.x * radius,
                (center.y + dir.y * radius * 0.55f).coerceIn(0.35f, 2.4f),
                center.z + dir.z * radius,
            )
            d.pos = p
            d.vel = Vector3(0f, 0f, 0f)
            d.entity.components[TransformComponent::class.java]?.setPosition(p)
        }
        lastCenter = center
        android.util.Log.i("MRBALL", "dust reseed around ${center}")
    }

    fun update(dt: Float, time: Float, palms: List<Vector3>) {
        if (dots.isEmpty()) return
        val center = cameraEntity?.components[TransformComponent::class.java]?.position
        if (center != null) {
            val moved = lastCenter?.let { distance(center, it) } ?: Float.MAX_VALUE
            if (moved > 1.2f) reseed(center)
        }

        for (d in dots) {
            val wander = Vector3(
                sin(time * 0.29f + d.phase),
                sin(time * 0.37f + d.phase * 1.6f) * 0.5f,
                cos(time * 0.26f + d.phase * 0.7f),
            )
            d.vel = d.vel + wander * (0.045f * dt)

            for (palm in palms) {
                val dx = d.pos.x - palm.x
                val dy = d.pos.y - palm.y
                val dz = d.pos.z - palm.z
                val dist = kotlin.math.sqrt(dx * dx + dy * dy + dz * dz)
                if (dist < AIRFLOW_RADIUS && dist > 1e-4f) {
                    val push = 1f - dist / AIRFLOW_RADIUS
                    val k = push * 2.4f * dt / dist
                    d.vel = d.vel + Vector3(dx * k, dy * k, dz * k)
                }
            }

            d.vel = d.vel * (1f - 1.1f * dt)
            d.pos = d.pos + d.vel * dt

            // 只允许在身体附近活动，跑远了拉回壳层内
            val c = center ?: lastCenter
            if (c != null) {
                val off = d.pos - c
                val r = kotlin.math.sqrt(off.x * off.x + off.y * off.y + off.z * off.z)
                if (r > outerRadius) {
                    val k = outerRadius / r
                    d.pos = c + off * k
                    d.vel = d.vel * 0.2f
                }
            }
            d.pos = Vector3(d.pos.x, d.pos.y.coerceIn(0.3f, 2.5f), d.pos.z)

            val breath = sin(time * d.pulseSpeed + d.phase)
            val scale = d.baseScale * (1f + 0.35f * breath)
            val glow = 0.75f + 0.45f * breath
            d.material.setEmissiveColor(
                Color4(
                    (d.color.red * glow).coerceIn(0f, 1f),
                    (d.color.green * glow).coerceIn(0f, 1f),
                    (d.color.blue * glow).coerceIn(0f, 1f),
                    1f,
                ),
            )
            d.entity.components[TransformComponent::class.java]?.apply {
                setPosition(d.pos)
                setScaleVector(Vector3(scale, scale, scale))
            }
        }
    }

    private fun distance(a: Vector3, b: Vector3): Float {
        val dx = a.x - b.x
        val dy = a.y - b.y
        val dz = a.z - b.z
        return kotlin.math.sqrt(dx * dx + dy * dy + dz * dz)
    }

    private companion object {
        const val AIRFLOW_RADIUS = 0.45f
    }
}

/**
 * 手腕魔法护腕：一圈光环 + 镶嵌宝石，跟随真实手腕关节。
 */
class MagicBracer {
    val root = Entity()
    private var built = false

    fun build() {
        if (built) return
        built = true
        val ring = ModelEntity(
            MeshResource.createTorus(0.028f, 0.006f),
            glassMaterial(Color4(1.00f, 0.80f, 0.35f, 1f), 0.85f),
        ).apply { setName("bracer_ring") }
        root.addChild(ring)

        val gem = ModelEntity(
            MeshResource.createSphere(0.010f),
            glassMaterial(Color4(0.36f, 0.86f, 1.00f, 1f), 0.9f),
        ).apply {
            setName("bracer_gem")
            components[TransformComponent::class.java]?.position = Vector3(0f, 0f, 0.028f)
        }
        root.addChild(gem)
    }

    fun follow(position: Vector3) {
        root.components[TransformComponent::class.java]?.position = position
    }
}

/**
 * 六棱水晶：用 6 片薄板围成一圈棱柱 + 顶部锥体，全部为多边形实体，不用贴图。
 * 半透明多色，靠 facet 之间的明暗差读出水晶感。
 */
fun spawnHexCrystal(
    parent: Entity,
    base: Vector3,
    height: Float,
    radius: Float,
    color: Color4,
    nameSuffix: String,
) {
    val body = Entity().apply {
        setName("hex_crystal_$nameSuffix")
        components[TransformComponent::class.java]?.position = base
    }

    val facetThickness = radius * 0.16f
    val facetWidth = radius * 0.95f
    val facetMesh = MeshResource.createBox(Vector3(facetWidth, height, facetThickness), 0.0f)
    val facetMat = glassMaterial(color, 0.52f)

    repeat(6) { i ->
        val angle = i * (PI.toFloat() / 3f)
        val facet = ModelEntity(facetMesh, facetMat).apply {
            setName("hex_facet_${nameSuffix}_$i")
        }
        facet.components[TransformComponent::class.java]?.apply {
            setPosition(Vector3(cos(angle) * radius * 0.86f, 0f, sin(angle) * radius * 0.86f))
            setEulerAngles(EulerAngles(0f, -angle, 0f))
        }
        body.addChild(facet)
    }

    // 顶端小锥面
    val tip = ModelEntity(
        MeshResource.createCone(radius * 0.92f, height * 0.22f),
        glassMaterial(color, 0.6f),
    ).apply {
        setName("hex_tip_$nameSuffix")
        components[TransformComponent::class.java]?.position = Vector3(0f, height * 0.5f, 0f)
    }
    body.addChild(tip)

    parent.addChild(body)
}

/**
 * 在扫描出的墙面上零星放置六棱水晶。只做"点状点缀"，不覆盖整面墙。
 */
fun decorateWall(
    anchorRoot: Entity,
    center: Vector3,
    size: Vector3,
    seed: Int,
    crystalCount: Int = 2,
) {
    if (crystalCount <= 0) return
    val rnd = Random(seed)
    val normal = Vector3(rnd.nextFloat() - 0.5f, 0f, rnd.nextFloat() - 0.5f).let {
        val len = kotlin.math.sqrt(it.x * it.x + it.z * it.z)
        if (len < 1e-4f) Vector3(0f, 0f, 1f) else Vector3(it.x / len, 0f, it.z / len)
    }
    val tangent = Vector3(-normal.z, 0f, normal.x)
    val halfWidth = maxOf(size.x, size.z, 0.6f) * 0.30f

    repeat(crystalCount) { i ->
        val height = 0.10f + rnd.nextFloat() * 0.16f
        val radius = 0.018f + rnd.nextFloat() * 0.012f
        val base = center +
            tangent * ((rnd.nextFloat() - 0.5f) * 2f * halfWidth) +
            Vector3(0f, (rnd.nextFloat() - 0.55f) * 0.5f, 0f) +
            normal * 0.03f
        spawnHexCrystal(
            parent = anchorRoot,
            base = base,
            height = height,
            radius = radius,
            color = MAGIC_PALETTE[rnd.nextInt(MAGIC_PALETTE.size)],
            nameSuffix = "${seed}_$i",
        )
    }
}

/** 单位化；长度为 0 时回退到 +Y，避免 NaN。 */
private fun Vector3.normalizeSafe(): Vector3 {
    val len = length()
    return if (len < 1e-5f) Vector3(0f, 1f, 0f) else Vector3(x / len, y / len, z / len)
}
