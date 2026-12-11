package com.example.mymrapp.content

import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.LoadType
import com.pico.spatial.core.ecs.ModelEntity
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
 * 空气里的光斑尘埃：朝向镜头的发光面片，而不是反光球体。
 * - 呼吸：尺寸与亮度按正弦缓慢起伏，每颗相位不同
 * - 漂浮：随机游走 + 阻尼，路径与速度各不相同
 * - 手经过：沿手掌向外的方向被"气流"带走
 */
class AmbientMagic(
    private val count: Int = 34,
    private val radiusXZ: Float = 1.45f,
    private val height: Float = 2.0f,
) {
    val root = Entity()
    var cameraEntity: Entity? = null

    private class Spot(
        val entity: Entity,
        val material: PhysicallyBasedMaterial,
        var pos: Vector3,
        var vel: Vector3,
        val phase: Float,
        val pulseSpeed: Float,
        val baseScale: Float,
    )

    private val spots = ArrayList<Spot>(count)

    fun build() {
        if (spots.isNotEmpty()) return
        val rnd = Random(2026)
        // 极薄的方片用来承载光斑贴图；厚度保留一点，避免单面朝向被裁掉
        val quad = MeshResource.createBox(Vector3(1f, 1f, 0.004f), 0f)
        val tex = runCatching {
            TextureResource.load("mote_glow.png", LoadType.FROM_ASSETS)
        }.onFailure {
            android.util.Log.i("MRBALL", "mote texture failed: ${it.message}")
        }.getOrNull()

        repeat(count) { i ->
            val color = MAGIC_PALETTE[i % MAGIC_PALETTE.size]
            val material = PhysicallyBasedMaterial.create(BlendingMode.ADD).apply {
                setBaseColor(Color4(color.red, color.green, color.blue, 1f))
                setOpacity(0.9f)
                setRoughness(1f)
                setMetallic(0f)
                if (tex != null) setBaseColorTexture(tex)
            }
            // 十字交叉双面片：不依赖朝向计算，从任何角度看都有一面正对镜头
            val spotEntity = Entity().apply { setName("light_spot_$i") }
            val front = ModelEntity(quad, material).apply { setName("light_spot_${i}_a") }
            val side = ModelEntity(quad, material).apply {
                setName("light_spot_${i}_b")
                components[TransformComponent::class.java]?.setEulerAngles(EulerAngles(0f, PI.toFloat() / 2f, 0f))
            }
            spotEntity.addChild(front)
            spotEntity.addChild(side)
            val entity = spotEntity
            val angle = rnd.nextFloat() * 2f * PI.toFloat()
            val dist = 0.4f + rnd.nextFloat() * radiusXZ
            val pos = Vector3(
                cos(angle) * dist,
                0.8f + rnd.nextFloat() * (height - 0.8f),
                sin(angle) * dist,
            )
            val baseScale = 0.035f + rnd.nextFloat() * 0.045f
            entity.components[TransformComponent::class.java]?.apply {
                setPosition(pos)
                setScaleVector(Vector3(baseScale, baseScale, 1f))
            }
            root.addChild(entity)
            spots.add(
                Spot(
                    entity = entity,
                    material = material,
                    pos = pos,
                    vel = Vector3(0f, 0f, 0f),
                    phase = rnd.nextFloat() * 2f * PI.toFloat(),
                    pulseSpeed = 0.6f + rnd.nextFloat() * 1.4f,
                    baseScale = baseScale,
                ),
            )
        }
    }

    fun update(dt: Float, time: Float, palms: List<Vector3>) {
        if (spots.isEmpty()) return
        val camPos = cameraEntity?.components[TransformComponent::class.java]?.position

        for (s in spots) {
            // 随机游走：三条不同频率的正弦，形成不重复的漂浮路径
            val wobble = Vector3(
                sin(time * 0.63f + s.phase),
                sin(time * 0.81f + s.phase * 1.7f) * 0.55f,
                cos(time * 0.57f + s.phase * 0.8f),
            )
            s.vel = s.vel + wobble * (0.05f * dt)

            // 手掌附近的气流：把手边的光斑推开
            for (palm in palms) {
                val d = s.pos - palm
                val dist = d.length()
                if (dist < AIRFLOW_RADIUS && dist > 1e-4f) {
                    val push = 1f - dist / AIRFLOW_RADIUS
                    s.vel = s.vel + d.normalizeSafe() * (push * 2.2f * dt)
                }
            }

            // 阻尼，避免越吹越快
            s.vel = s.vel * (1f - 0.9f * dt)
            s.pos = s.pos + s.vel * dt

            // 软性边界，跑远了拉回来
            val r = kotlin.math.sqrt(s.pos.x * s.pos.x + s.pos.z * s.pos.z)
            if (r > radiusXZ * 1.15f) {
                val k = (radiusXZ * 1.15f) / r
                s.pos = Vector3(s.pos.x * k, s.pos.y, s.pos.z * k)
                s.vel = s.vel * 0.3f
            }
            if (s.pos.y < 0.15f || s.pos.y > height * 1.15f) {
                s.pos = Vector3(s.pos.x, s.pos.y.coerceIn(0.15f, height * 1.15f), s.pos.z)
                s.vel = Vector3(s.vel.x, 0f, s.vel.z)
            }

            // 呼吸：尺寸与亮度一起起伏
            val breath = sin(time * s.pulseSpeed + s.phase)
            val scale = s.baseScale * (1f + 0.28f * breath)
            val opacity = (0.72f + 0.28f * breath).coerceIn(0.35f, 1f)
            s.material.setOpacity(opacity)

            val t = s.entity.components[TransformComponent::class.java] ?: continue
            t.setPosition(s.pos)
            t.setScaleVector(Vector3(scale, scale, scale))
        }
    }

    private companion object {
        const val AIRFLOW_RADIUS = 0.42f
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
