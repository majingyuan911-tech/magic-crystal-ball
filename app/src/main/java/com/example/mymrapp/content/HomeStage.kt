package com.example.mymrapp.content

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.pico.spatial.core.ecs.CollisionComponent
import com.pico.spatial.core.ecs.Component
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.ModelEntity
import com.pico.spatial.core.ecs.PhysicsVelocityComponent
import com.pico.spatial.core.ecs.RigidBodyComponent
import com.pico.spatial.core.ecs.SceneUpdateContext
import com.pico.spatial.core.ecs.System as EcsSystem
import com.pico.spatial.core.ecs.TransformComponent
import com.pico.spatial.core.ecs.resource.Material
import com.pico.spatial.core.ecs.resource.MeshResource
import com.pico.spatial.core.ecs.resource.PhysicallyBasedMaterial
import com.pico.spatial.core.ecs.resource.PhysicsMaterialResource
import com.pico.spatial.core.ecs.resource.ShapeResource
import com.pico.spatial.core.ecs.simulation.CollisionDetectionMode
import com.pico.spatial.core.ecs.simulation.CollisionFilter
import com.pico.spatial.core.ecs.simulation.CollisionGroup
import com.pico.spatial.core.ecs.simulation.CollisionInfoDetailLevel
import com.pico.spatial.core.ecs.simulation.CollisionResponseMode
import com.pico.spatial.core.ecs.simulation.MassProperties
import com.pico.spatial.core.ecs.simulation.RigidBodyMode
import com.pico.spatial.core.lifecycle.Cancellable
import com.pico.spatial.core.math.Color4
import com.pico.spatial.core.math.Quat
import com.pico.spatial.core.math.Vector3
import com.pico.spatial.sense.base.AnchorUpdate
import com.pico.spatial.sense.mesh.MeshAnchor
import com.pico.spatial.sense.mesh.MeshTrackingManager
import com.pico.spatial.tracking.hand.HandJoint
import com.pico.spatial.tracking.hand.HandTrackingData
import com.pico.spatial.tracking.hand.HandTrackingProvider
import com.pico.spatial.ui.foundation.content.SpatialView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlin.random.Random

/**
 * MR 乒乓球 demo:
 *  - 左手掌心朝上 -> 在掌心生成一颗随机颜色的球
 *  - 右手拇指/食指捏合 -> 抓住最近的球，松开时按手速抛出
 *  - 球是刚体，弹性接近乒乓球，会与扫描出的空间网格（墙/桌/地板）反弹
 *  - 手掌靠近球并挥动 -> 把球打回去
 */

/** 碰撞分组：球与房间网格互相碰撞，手掌作为运动学"手拍"。 */
private const val GROUP_BALL = 1u
private const val GROUP_ROOM = 2u
private const val GROUP_PALM = 4u

private const val BALL_RADIUS = 0.02f          // 乒乓球 40mm 直径
private const val PALM_BAT_RADIUS = 0.07f
private const val SPAWN_COOLDOWN_NS = 800_000_000L
private const val PALM_UP_DOT = 0.55f          // 掌心法线与世界上方向夹角门限
private const val PINCH_GRAB = 0.85f
private const val PINCH_RELEASE = 0.45f
private const val MAX_BALLS = 6

/** 按类型把组件挂到实体上（ComponentSet 的 set 在 Kotlin 侧用类型索引最稳）。 */
private inline fun <reified T : Component> Entity.setComponent(component: T) {
    components[T::class.java] = component
}

@Composable
fun HomeStage() {
    val handProvider = remember { HandTrackingProvider() }
    val world = remember { BallWorld() }
    val room = remember { MeshRoom() }

    // 注册 ECS System：引擎会按帧调用它的 update(context)
    DisposableEffect(handProvider) {
        BallRuntime.world = world
        handProvider.start()
        EcsSystem.register(BallSystem::class.java)
        onDispose {
            EcsSystem.unregister(BallSystem::class.java)
            handProvider.stop()
            BallRuntime.world = null
        }
    }

    // 只把手部数据写进持有者，避免每帧重组
    LaunchedEffect(handProvider) {
        handProvider.dataFlow.collect { BallRuntime.hand = it }
    }

    DisposableEffect(Unit) {
        room.start()
        onDispose {
            room.stop()
            world.dispose()
        }
    }

    SpatialView(
        modifier = androidx.compose.ui.Modifier.fillMaxSize(),
        initial = { content, _ ->
            content.addEntity(room.root)
            content.addEntity(world.root)
            content.addEntity(fallbackFloor())
        },
    )
}

/**
 * 兜底隐形地板：模拟器或尚未扫到网格的房间也能看到球落地反弹。
 * 和空间网格用同一个碰撞分组，两者可以叠加生效。
 */
private fun fallbackFloor(): Entity {
    val size = Vector3(6f, 0.02f, 6f)
    return Entity().apply {
        setName("fallback_floor")
        components[TransformComponent::class.java]?.position = Vector3(0f, -0.01f, 0f)
        setComponent(
            CollisionComponent(
                collisionShape = listOf(ShapeResource.createBox(size = size)),
                physicsMaterial = PhysicsMaterialResource(
                    staticFriction = 0.3f,
                    dynamicFriction = 0.3f,
                    restitution = 0.85f,
                ),
                collisionResponseMode = CollisionResponseMode.COLLIDER_FULL,
                collisionFilter = CollisionFilter(
                    group = CollisionGroup(GROUP_ROOM),
                    mask = CollisionGroup(GROUP_BALL),
                ),
                collisionInfoDetailLevel = CollisionInfoDetailLevel.BRIEF,
            ),
        )
    }
}

/**
 * System 由引擎实例化，Compose 侧只能通过这个持有者把世界与手部数据交给它。
 */
object BallRuntime {
    var world: BallWorld? = null
    @Volatile var hand: HandTrackingData? = null
    private val empty = HandTrackingData(null, null, 0L)
    fun handOrDefault(): HandTrackingData = hand ?: empty
}

/**
 * 逐帧逻辑的载体：引擎每帧调用一次 [update]，[SceneUpdateContext.deltaTime] 是上一帧耗时。
 * 出球、抓取、投掷、手拍回击、越界回收都在这里推进，不再依赖 Compose 重组。
 */
class BallSystem : EcsSystem() {
    override fun update(context: SceneUpdateContext) {
        BallRuntime.world?.step(BallRuntime.handOrDefault(), context.deltaTime)
    }
}


/** 把扫描到的空间网格变成静态碰撞体，球撞上去会真实反弹。 */
private class MeshRoom {
    val root = Entity()
    private val entities = HashMap<Any, Entity>()
    private var subscription: Cancellable? = null
    private val scope = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob())

    fun start() {
        roomOwner = this
        MeshTrackingManager.start()
        subscription = MeshTrackingManager.subscribeAnchorUpdate { update ->
            when (update.event) {
                AnchorUpdate.Event.ADDED, AnchorUpdate.Event.UPDATED ->
                    scope.launch { upsert(update.anchor) }
                AnchorUpdate.Event.REMOVED -> scope.launch { remove(update.anchor) }
                else -> Unit
            }
        }
    }

    fun stop() {
        subscription?.cancel()
        subscription = null
        runCatching { MeshTrackingManager.stop() }
        entities.values.forEach { runCatching { it.destroy() } }
        entities.clear()
    }

    private suspend fun upsert(anchor: MeshAnchor) {
        val key = anchor.anchorUUID
        val mesh = runCatching { MeshResource.loadFromMeshAnchor(anchor.anchorUUID) }.getOrNull() ?: return
        val existing = entities[key]
        if (existing != null) {
            existing.components[com.pico.spatial.core.ecs.ModelComponent::class.java]?.mesh = mesh
            existing.components[CollisionComponent::class.java]?.collisionShape =
                listOf(ShapeResource.createStaticMesh(mesh))
            return
        }
        val material = PhysicallyBasedMaterial.create().apply {
            setBaseColor(Color4(0.55f, 0.75f, 0.95f, 0.18f))
            setOpacity(0.18f)
        }
        val entity = ModelEntity(mesh, material).apply {
            setComponent(
                CollisionComponent(
                    collisionShape = listOf(ShapeResource.createStaticMesh(mesh)),
                    physicsMaterial = PhysicsMaterialResource(
                        staticFriction = 0.4f,
                        dynamicFriction = 0.4f,
                        restitution = 0.6f,
                    ),
                    collisionResponseMode = CollisionResponseMode.COLLIDER_FULL,
                    collisionFilter = CollisionFilter(
                        group = CollisionGroup(GROUP_ROOM),
                        mask = CollisionGroup(GROUP_BALL),
                    ),
                    collisionInfoDetailLevel = CollisionInfoDetailLevel.BRIEF,
                ),
            )
        }
        anchor.transform.let { t ->
            entity.components[TransformComponent::class.java]?.apply {
                setPosition(t.position)
                setEulerAngles(t.rotation)
            }
        }
        entities[key] = entity
        root.addChild(entity)
        android.util.Log.i("MRBALL", "mesh collider added, total=${entities.size}")
    }

    private fun remove(anchor: MeshAnchor) {
        entities.remove(anchor.anchorUUID)?.destroy()
    }

    companion object {
        var roomOwner: MeshRoom? = null
    }
}

/** 球世界：生成、抓取、抛出、手拍回击、越界回收。 */
class BallWorld {
    val root = Entity()

    private data class BallEntity(
        val entity: Entity,
        val radius: Float,
        var held: Boolean = false,
        var lastPalmHit: Long = 0L,
    )

    private val balls = ArrayList<BallEntity>()
    private var lastSpawnNs = 0L
    private var lastFrameNs = 0L
    private var pinchReleased = true

    private var heldBall: BallEntity? = null
    private var graspOffset = Vector3.ZERO
    private var lastHandPos = Vector3.ZERO
    private var handVelocity = Vector3.ZERO
    private var leftPalmLast = Vector3.ZERO
    private var leftPalmSeenNs = 0L
    private var autoDemoNs = 0L
    private var lastLogNs = 0L

    fun step(data: HandTrackingData, deltaTime: Float) {
        val now = System.nanoTime()
        val dt = deltaTime.coerceIn(0.001f, 0.1f)
        if (now - lastLogNs > 1_000_000_000L) {
            lastLogNs = now
            android.util.Log.d(
                "MRBALL",
                "step balls=${balls.size} left=${data.left != null} right=${data.right != null} " +
                    "pinch=${data.rightPinch?.isReady}",
            )
        }
        val leftPose = data.left
        val rightPose = data.right
        val leftPalm = leftPose?.let { palmWorld(it) }
        val rightPalm = rightPose?.let { palmWorld(it) }
        val pinch = data.rightPinch

        // 1. 左手掌心朝上 -> 生成球
        if (leftPose != null && leftPalm != null) {
            val up = leftPose[HandJoint.Index.PALM].rotation.rotateVector(Vector3(0f, 1f, 0f))
            val palmUp = up.y > PALM_UP_DOT
            val lastPos = leftPalmLast
            val moved = if (leftPalmSeenNs == 0L) 0f else distance(leftPalm, lastPos)
            leftPalmLast = leftPalm
            leftPalmSeenNs = now
            if (palmUp && moved < 0.05f && now - lastSpawnNs > SPAWN_COOLDOWN_NS) {
                spawnBall(at = leftPalm + Vector3(0f, 0.05f, 0f))
                lastSpawnNs = now
            }
        }

        // 2. 右手捏合 -> 抓住 / 松开
        val pinchValue = if (pinch != null && pinch.isReady) pinch.pinchValue else 0f
        val pinchPos = if (pinch != null && pinch.isReady) {
            root.convertPositionFrom(pinch.pinchPose.position, null)
        } else null

        if (pinchPos != null) {
            handVelocity = (pinchPos - lastHandPos) * (1f / dt)
            lastHandPos = pinchPos
        }

        if (pinchValue > PINCH_GRAB && pinchReleased && heldBall == null && pinchPos != null) {
            val target = nearestBall(pinchPos, maxDistance = 0.15f)
            if (target != null) {
                grab(target, pinchPos)
                pinchReleased = false
            }
        } else if (pinchValue < PINCH_RELEASE && heldBall == null) {
            pinchReleased = true
        }

        val held = heldBall
        if (held != null) {
            if (pinchPos != null) {
                held.entity.components[TransformComponent::class.java]?.position = pinchPos + graspOffset
            }
            if (pinchValue < PINCH_RELEASE) {
                release(held)
                pinchReleased = false
            }
        }

        // 3. 手掌/拳头把球打回去（左右手都算）
        val palms = listOfNotNull(leftPalm, rightPalm)
        for (ball in balls) {
            if (ball.held) continue
            val pos = ball.entity.components[TransformComponent::class.java]?.position ?: continue
            for (palm in palms) {
                val d = distance(pos, palm)
                if (d < PALM_BAT_RADIUS + ball.radius && now - ball.lastPalmHit > 150_000_000L) {
                    val dir = (pos - palm)
                    val speed = maxOf(dir.length() * 6f, 2.2f)
                    pushBall(ball, dir.normalizeSafe() * speed)
                    ball.lastPalmHit = now
                }
            }
        }

        // 5. 无手部追踪数据时（模拟器/未授权）自动出球，便于验证物理与网格反弹
        if (leftPose == null && rightPose == null && pinch == null) {
            if (now - autoDemoNs > 2_000_000_000L) {
                autoDemoNs = now
                if (now - lastSpawnNs > 1_500_000_000L) {
                    spawnBall(at = Vector3(0f, 1.35f, 0.55f))
                    lastSpawnNs = now
                }
            }
        } else {
            autoDemoNs = now
        }

        // 4. 越界回收
        val it = balls.iterator()
        while (it.hasNext()) {
            val ball = it.next()
            val pos = ball.entity.components[TransformComponent::class.java]?.position ?: continue
            if (pos.length() > 12f || pos.y < -1.5f) {
                if (ball === heldBall) heldBall = null
                ball.entity.removeFromParent()
                ball.entity.destroy()
                it.remove()
            }
        }
    }

    private fun palmWorld(pose: com.pico.spatial.tracking.hand.HandPose): Vector3 =
        root.convertPositionFrom(pose[HandJoint.Index.PALM].position, null)

    private fun nearestBall(position: Vector3, maxDistance: Float): BallEntity? =
        balls.filter { !it.held }
            .map { it to distance(it.entity.components[TransformComponent::class.java]!!.position, position) }
            .filter { it.second <= maxDistance }
            .minByOrNull { it.second }
            ?.first

    private fun grab(ball: BallEntity, handPos: Vector3) {
        val pos = ball.entity.components[TransformComponent::class.java]?.position ?: return
        ball.held = true
        heldBall = ball
        graspOffset = pos - handPos
        ball.entity.components[RigidBodyComponent::class.java]?.apply {
            rigidBodyMode = RigidBodyMode.KINEMATIC
            isAffectedByGravity = false
        }
        ball.entity.setComponent(PhysicsVelocityComponent(Vector3.ZERO, Vector3.ZERO))
    }

    private fun release(ball: BallEntity) {
        ball.held = false
        heldBall = null
        ball.entity.components[RigidBodyComponent::class.java]?.apply {
            rigidBodyMode = RigidBodyMode.DYNAMIC
            isAffectedByGravity = true
        }
        val raw = handVelocity * 0.55f
        val v = if (raw.length() > 6f) raw.normalizeSafe() * 6f else raw
        ball.entity.setComponent(PhysicsVelocityComponent(v, Vector3.ZERO))
    }

    private fun pushBall(ball: BallEntity, velocity: Vector3) {
        ball.entity.components[PhysicsVelocityComponent::class.java]?.linearVelocity = velocity
    }

    private fun spawnBall(at: Vector3) {
        if (balls.size >= MAX_BALLS) {
            balls.firstOrNull()?.let {
                it.entity.removeFromParent()
                it.entity.destroy()
                balls.remove(it)
            }
        }
        val material = PhysicallyBasedMaterial.create().apply {
            setBaseColor(
                Color4(
                    Random.nextFloat() * 0.8f + 0.2f,
                    Random.nextFloat() * 0.8f + 0.2f,
                    Random.nextFloat() * 0.8f + 0.2f,
                    1f,
                ),
            )
        }
        val mesh = MeshResource.createSphere(BALL_RADIUS)
        val entity = ModelEntity(mesh, material as Material).apply {
            setName("mr_ball")
            components[TransformComponent::class.java]?.position = at
            setComponent(
                CollisionComponent(
                    collisionShape = listOf(ShapeResource.createSphere(BALL_RADIUS)),
                    physicsMaterial = PhysicsMaterialResource(
                        staticFriction = 0.1f,
                        dynamicFriction = 0.1f,
                        restitution = 0.9f,
                    ),
                    collisionResponseMode = CollisionResponseMode.COLLIDER_FULL,
                    collisionFilter = CollisionFilter(
                        group = CollisionGroup(GROUP_BALL),
                        mask = CollisionGroup(GROUP_ROOM),
                    ),
                    collisionInfoDetailLevel = CollisionInfoDetailLevel.BRIEF,
                ),
            )
            setComponent(
                RigidBodyComponent().apply {
                    rigidBodyMode = RigidBodyMode.DYNAMIC
                    isAffectedByGravity = true
                    massProperties = MassProperties(
                        mass = 0.0027f,
                        centerOfMass = Vector3.ZERO,
                        inertia = Vector3(0.0001f),
                        orientationOfInertia = Quat.identity(),
                    )
                    linearDamping = 0.02f
                    angularDamping = 0.05f
                    collisionDetectionMode = CollisionDetectionMode.CONTINUOUS
                },
            )
            setComponent(PhysicsVelocityComponent(Vector3(0f, -0.2f, 0f), Vector3.ZERO))
        }
        root.addChild(entity)
        balls.add(BallEntity(entity, BALL_RADIUS))
        lastSpawnNs = System.nanoTime()
        android.util.Log.d("MRBALL", "spawn at=$at total=${balls.size}")
    }

    fun dispose() {
        balls.forEach { runCatching { it.entity.destroy() } }
        balls.clear()
        heldBall = null
    }

    private fun distance(a: Vector3, b: Vector3): Float {
        val dx = a.x - b.x
        val dy = a.y - b.y
        val dz = a.z - b.z
        return kotlin.math.sqrt(dx * dx + dy * dy + dz * dz)
    }

    private fun Vector3.normalizeSafe(): Vector3 {
        val len = length()
        return if (len < 1e-5f) Vector3(0f, 1f, 0f) else Vector3(x / len, y / len, z / len)
    }
}
