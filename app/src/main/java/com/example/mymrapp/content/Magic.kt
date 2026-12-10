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
import com.pico.spatial.core.math.Vector3
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/** 魔法色板：冰蓝 / 品红 / 翠绿 / 琥珀 / 紫罗兰 / 珊瑚 */
val MAGIC_PALETTE = listOf(
    Color4(0.36f, 0.86f, 1.00f, 1f),
    Color4(1.00f, 0.36f, 0.76f, 1f),
    Color4(0.52f, 1.00f, 0.58f, 1f),
    Color4(1.00f, 0.74f, 0.26f, 1f),
    Color4(0.70f, 0.46f, 1.00f, 1f),
    Color4(1.00f, 0.46f, 0.36f, 1f),
)

/** 半透明发光材质：用于魔法球与光晕。 */
fun magicMaterial(color: Color4, opacity: Float, additive: Boolean = false): Material {
    val mode = if (additive) BlendingMode.ADD else BlendingMode.TRANSPARENT
    return PhysicallyBasedMaterial.create(mode).apply {
        setBaseColor(Color4(color.red, color.green, color.blue, opacity))
        setOpacity(opacity)
        setEmissiveColor(
            Color4(color.red * 0.85f, color.green * 0.85f, color.blue * 0.85f, 1f),
        )
        setRoughness(0.12f)
        setMetallic(0f)
    }
}

/** 实心微光材质：水晶、宝石等需要实体感的装饰。 */
fun crystalMaterial(color: Color4): Material =
    PhysicallyBasedMaterial.create(BlendingMode.OPAQUE).apply {
        setBaseColor(color)
        setEmissiveColor(
            Color4(color.red * 0.55f, color.green * 0.55f, color.blue * 0.55f, 1f),
        )
        setRoughness(0.25f)
        setMetallic(0.15f)
    }

/**
 * 空气里漂浮的魔法尘埃：一批小光点缓慢上下浮动、绕自身的圆周漂移。
 * 由 System 每帧推进，不依赖粒子组件，开销可控。
 */
class AmbientMagic(
    private val count: Int = 40,
    private val radius: Float = 1.9f,
    private val height: Float = 2.0f,
) {
    val root = Entity()
    private val motes = ArrayList<Mote>(count)

    private class Mote(
        val entity: Entity,
        val origin: Vector3,
        val phase: Float,
        val speed: Float,
        val orbit: Float,
        val bob: Float,
    )

    fun build() {
        if (motes.isNotEmpty()) return
        val rnd = Random(2026)
        repeat(count) { i ->
            val color = MAGIC_PALETTE[i % MAGIC_PALETTE.size]
            val mesh = MeshResource.createSphere(0.016f + rnd.nextFloat() * 0.014f)
            val entity = ModelEntity(mesh, magicMaterial(color, 0.75f, additive = true)).apply {
                setName("magic_mote_$i")
            }
            val angle = rnd.nextFloat() * 2f * PI.toFloat()
            val dist = 0.5f + rnd.nextFloat() * radius
            val origin = Vector3(
                cos(angle) * dist,
                0.35f + rnd.nextFloat() * height,
                sin(angle) * dist,
            )
            entity.components[TransformComponent::class.java]?.position = origin
            root.addChild(entity)
            motes.add(
                Mote(
                    entity = entity,
                    origin = origin,
                    phase = rnd.nextFloat() * 2f * PI.toFloat(),
                    speed = 0.15f + rnd.nextFloat() * 0.25f,
                    orbit = 0.06f + rnd.nextFloat() * 0.14f,
                    bob = 0.08f + rnd.nextFloat() * 0.18f,
                ),
            )
        }
    }

    fun update(time: Float) {
        for (m in motes) {
            val a = m.phase + time * m.speed
            val pos = Vector3(
                m.origin.x + cos(a) * m.orbit,
                m.origin.y + sin(a * 1.7f) * m.bob,
                m.origin.z + sin(a) * m.orbit,
            )
            m.entity.components[TransformComponent::class.java]?.position = pos
        }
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
            magicMaterial(Color4(1.00f, 0.80f, 0.35f, 1f), 0.9f, additive = true),
        ).apply { setName("bracer_ring") }
        root.addChild(ring)

        val gem = ModelEntity(
            MeshResource.createSphere(0.010f),
            crystalMaterial(Color4(0.36f, 0.86f, 1.00f, 1f)),
        ).apply {
            setName("bracer_gem")
            components[TransformComponent::class.java]?.position = Vector3(0f, 0f, 0.028f)
        }
        root.addChild(gem)

        val glow = ModelEntity(
            MeshResource.createSphere(0.020f),
            magicMaterial(Color4(0.40f, 0.90f, 1.00f, 1f), 0.35f, additive = true),
        ).apply {
            setName("bracer_glow")
            components[TransformComponent::class.java]?.position = Vector3(0f, 0f, 0.028f)
        }
        root.addChild(glow)
    }

    fun follow(position: Vector3) {
        root.components[TransformComponent::class.java]?.position = position
    }
}

/** 窗外魔法世界：用提供的风景图作为基础色 + 自发光贴图。 */
private var cachedWindowTexture: TextureResource? = null

fun windowMaterial(): Material {
    val tex = cachedWindowTexture ?: runCatching {
        TextureResource.load("magic_world.jpg", LoadType.FROM_ASSETS)
    }.onFailure {
        android.util.Log.i("MRBALL", "magic world texture failed: ${it.message}")
    }.getOrNull()?.also { cachedWindowTexture = it }

    return PhysicallyBasedMaterial.create(
        if (tex != null) BlendingMode.OPAQUE else BlendingMode.TRANSPARENT,
    ).apply {
        if (tex != null) {
            setBaseColorTexture(tex)
            setEmissiveTexture(tex)
            setEmissiveColor(Color4(0.85f, 0.85f, 1.0f, 1f))
            setRoughness(0.35f)
            setMetallic(0f)
        } else {
            setBaseColor(Color4(0.55f, 0.45f, 1.0f, 0.62f))
            setOpacity(0.62f)
            setEmissiveColor(Color4(0.5f, 0.4f, 1.0f, 1f))
        }
    }
}

/**
 * 墙面魔法装饰：在扫描出的网格锚点附近放置悬浮水晶与一扇"魔法窗"。
 * 窗子是一块自发光面板，代表窗外透进来的魔法世界光。
 */
fun decorateWall(
    anchorRoot: Entity,
    center: Vector3,
    size: Vector3,
    seed: Int,
    withWindow: Boolean = true,
    crystalCount: Int = 3,
) {
    val rnd = Random(seed)
    val normal = Vector3(rnd.nextFloat() - 0.5f, 0f, rnd.nextFloat() - 0.5f).let {
        val len = kotlin.math.sqrt(it.x * it.x + it.z * it.z)
        if (len < 1e-4f) Vector3(0f, 0f, 1f) else Vector3(it.x / len, 0f, it.z / len)
    }
    val tangent = Vector3(-normal.z, 0f, normal.x)

    // 一扇魔法窗：用窗外魔法世界贴图，让"墙后是另一个世界"成立
    val windowW = 0.55f + rnd.nextFloat() * 0.35f
    val windowH = 0.75f + rnd.nextFloat() * 0.35f
    if (withWindow) {
    val window = ModelEntity(
        MeshResource.createBox(Vector3(windowW, windowH, 0.015f), 0.02f),
        windowMaterial(),
    ).apply {
        setName("magic_window_${rnd.nextInt(10000)}")
        components[TransformComponent::class.java]?.position =
            center + Vector3(0f, 0.15f, 0f) + normal * 0.02f
    }
    anchorRoot.addChild(window)
    }

    // 悬浮水晶（数量由调用方控制）
    repeat(crystalCount) { i ->
        val h = 0.10f + rnd.nextFloat() * 0.22f
        val crystal = ModelEntity(
            MeshResource.createCone(0.02f + rnd.nextFloat() * 0.02f, h),
            crystalMaterial(MAGIC_PALETTE[rnd.nextInt(MAGIC_PALETTE.size)]),
        ).apply {
            setName("crystal_${rnd.nextInt(10000)}_$i")
            components[TransformComponent::class.java]?.position =
                center + tangent * ((rnd.nextFloat() - 0.5f) * maxOf(size.x, 0.6f)) +
                    Vector3(0f, (rnd.nextFloat() - 0.5f) * 0.6f, 0f) +
                    normal * (0.03f + rnd.nextFloat() * 0.05f)
        }
        anchorRoot.addChild(crystal)

        // 水晶外围的柔光
        val halo = ModelEntity(
            MeshResource.createSphere(0.045f + rnd.nextFloat() * 0.02f),
            magicMaterial(MAGIC_PALETTE[rnd.nextInt(MAGIC_PALETTE.size)], 0.28f, additive = true),
        ).apply {
            setName("crystal_halo_${rnd.nextInt(10000)}_$i")
            components[TransformComponent::class.java]?.position =
                crystal.components[TransformComponent::class.java]?.position ?: center
        }
        anchorRoot.addChild(halo)
    }
}
