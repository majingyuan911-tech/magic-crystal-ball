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
 * 空气里的魔法尘埃：使用 SDK 原生粒子组件（自发光加法混合），不使用任何贴图。
 * - 多组发射器分布在房间不同位置，粒子缓慢上浮/飘散
 * - 每颗粒子自带生命周期，颜色从色板取，天然有淡入淡出
 * - 手靠近时把最近的发射器挪到掌心，形成"手周围气流搅动尘埃"的效果
 */
class AmbientMagic(
    private val emitterCount: Int = 5,
    private val radiusXZ: Float = 1.5f,
    private val height: Float = 2.0f,
) {
    val root = Entity()
    var cameraEntity: Entity? = null

    private class Emitter(
        val entity: Entity,
        val component: ParticleComponent,
        val home: Vector3,
    )

    private val emitters = ArrayList<Emitter>(emitterCount)
    private var handEmitter: Emitter? = null

    fun build() {
        if (emitters.isNotEmpty()) return
        val rnd = Random(2026)
        repeat(emitterCount) { i ->
            val angle = rnd.nextFloat() * 2f * PI.toFloat()
            val dist = 0.35f + rnd.nextFloat() * radiusXZ
            val home = Vector3(
                cos(angle) * dist,
                0.9f + rnd.nextFloat() * (height - 0.9f),
                sin(angle) * dist,
            )
            val comp = ParticleComponent().apply {
                birthRate = 14f
                lifetime = 9f
                startSize = 0.035f
                startSpeed = 0.035f
                emitSpreadingAngle = 180f
                maxParticleCount = 120
                blendingMode = ParticleBlendingMode.ADDITIVE
                val c = MAGIC_PALETTE[i % MAGIC_PALETTE.size]
                startColor = ParticleColorVaryingProperty(
                    ParticleVaryingPropertyType.CONSTANT,
                    c,
                    c,
                )
            }
            val entity = Entity().apply {
                setName("dust_emitter_$i")
                components[TransformComponent::class.java]?.position = home
                setComponentLocal(comp)
            }
            root.addChild(entity)
            emitters.add(Emitter(entity, comp, home))
        }
        android.util.Log.i("MRBALL", "ambient particle emitters=${emitters.size}")
    }

    fun update(dt: Float, time: Float, palms: List<Vector3>) {
        if (emitters.isEmpty()) return
        // 让最近的一个发射器跟着手掌走：手一动，尘埃就像被气流搅起来
        val palm = palms.firstOrNull()
        if (palm != null) {
            val target = emitters.minByOrNull { e ->
                val p = e.entity.components[TransformComponent::class.java]?.position ?: e.home
                distance(p, palm)
            }
            if (target != null) {
                target.entity.components[TransformComponent::class.java]?.position = palm
                target.component.birthRate = 26f
                handEmitter = target
            }
        } else {
            handEmitter?.let { e ->
                e.entity.components[TransformComponent::class.java]?.position = e.home
                e.component.birthRate = 14f
                handEmitter = null
            }
        }
        // 其余发射器轻微起伏，避免看起来完全静止
        for ((i, e) in emitters.withIndex()) {
            if (e === handEmitter) continue
            val bob = sin(time * 0.35f + i * 1.7f) * 0.06f
            e.entity.components[TransformComponent::class.java]?.position =
                Vector3(e.home.x, e.home.y + bob, e.home.z)
        }
    }

    private fun distance(a: Vector3, b: Vector3): Float {
        val dx = a.x - b.x
        val dy = a.y - b.y
        val dz = a.z - b.z
        return kotlin.math.sqrt(dx * dx + dy * dy + dz * dz)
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
