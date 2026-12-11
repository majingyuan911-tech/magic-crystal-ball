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
import com.pico.spatial.core.ecs.AnchorEntity
import com.pico.spatial.core.ecs.anchor.AnchorTarget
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

private const val BALL_RADIUS = 0.035f          // 加大：更接近手心能握住的球
private const val THROW_MAX_SPEED = 3.0f        // 投掷上限，放慢节奏
private const val PALM_BAT_RADIUS = 0.07f
private const val SPAWN_COOLDOWN_NS = 800_000_000L
private const val PALM_UP_DOT = 0.55f          // 掌心法线与世界上方向夹角门限
private const val PINCH_GRAB = 0.85f
private const val PINCH_RELEASE = 0.45f
private const val MAX_BALLS = 6
private const val MAX_CRYSTALS = 1

/** 按类型把组件挂到实体上（ComponentSet 的 set 在 Kotlin 侧用类型索引最稳）。 */
private inline fun <reified T : Component> Entity.setComponent(component: T) {
    components[T::class.java] = component
}

@Composable
fun HomeStage() {
    val handProvider = remember { HandTrackingProvider() }
    val world = remember { BallWorld() }
    val room = remember { MeshRoom() }
    val ambient = remember { AmbientMagic() }
    val bracer = remember { MagicBracer() }
    // 相机目标锚点：让光斑面片始终朝向用户
    val cameraAnchor = remember { AnchorEntity(AnchorTarget.createCameraTarget()) }

    DisposableEffect(handProvider) {
        BallRuntime.world = world
        BallRuntime.ambient = ambient
        BallRuntime.bracer = bracer
        ambient.cameraEntity = cameraAnchor
        ambient.build()
        handProvider.start()
        EcsSystem.register(BallSystem::class.java)
        onDispose {
            EcsSystem.unregister(BallSystem::class.java)
            handProvider.stop()
            BallRuntime.world = null
            BallRuntime.ambient = null
            BallRuntime.bracer = null
        }
    }

    // 手镯要加载模型，放到协程里
    LaunchedEffect(bracer) { bracer.build() }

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
            content.addEntity(cameraAnchor)
            content.addEntity(ambient.root)
            content.addEntity(bracer.root)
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
    var ambient: AmbientMagic? = null
    var bracer: MagicBracer? = null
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
        BallRuntime.world?.step(
            BallRuntime.handOrDefault(),
            context.deltaTime,
            BallRuntime.ambient,
            BallRuntime.bracer,
        )
    }
}


/** 把扫描到的空间网格变成静态碰撞体，球撞上去会真实反弹。 */
private class MeshRoom {
    val root = Entity()
    private val entities = HashMap<Any, Entity>()
    private var subscription: Cancellable? = null
    private var decorCrystals = 0
    private val clusterCenters = ArrayList<Vector3>()
    private val crystals = CrystalDecor(maxTotal = 6, maxClusters = 2)
    private val plainBunch = CrystalBunchDecor("asset://models/Crystal2.usdz", null, maxTotal = 1)
    private val redBunch = CrystalBunchDecor(
        "asset://models/Crystal2.usdz",
        com.pico.spatial.core.math.Color4(0.95f, 0.14f, 0.12f, 1f),
        maxTotal = 1,
        spinOffset = 137f,
        tiltX = 18f,
    )
    private var decorBunches = 0

    /** 最薄的轴就是表面法线方向；水平面用上下，竖直面朝房间中心。 */
    private fun surfaceNormal(size: Vector3, center: Vector3): Vector3 {
        val ax = size.x
        val ay = size.y
        val az = size.z
        if (ay <= ax && ay <= az) {
            return if (center.y < 1.0f) Vector3(0f, 1f, 0f) else Vector3(0f, -1f, 0f)
        }
        if (ax <= az) {
            return Vector3(if (center.x > 0f) -1f else 1f, 0f, 0f)
        }
        return Vector3(0f, 0f, if (center.z > 0f) -1f else 1f)
    }
    private val scope = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob())

    fun start() {
        roomOwner = this
        // 空间网格需要 SPATIAL_DATA 权限；任何一步失败都不能拖垮整个场景
        val started = runCatching { MeshTrackingManager.start() }
        android.util.Log.i("MRBALL", "mesh start ok=${started.isSuccess} err=${started.exceptionOrNull()?.message}")
        subscription = runCatching {
            MeshTrackingManager.subscribeAnchorUpdate { update ->
                when (update.event) {
                    AnchorUpdate.Event.ADDED, AnchorUpdate.Event.UPDATED ->
                        scope.launch { upsert(update.anchor) }
                    AnchorUpdate.Event.REMOVED -> scope.launch { remove(update.anchor) }
                    else -> Unit
                }
            }
        }.onFailure {
            android.util.Log.i("MRBALL", "mesh subscribe failed: ${it.message}")
        }.getOrNull()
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
            existing.components[CollisionComponent::class.java]?.collisionShape =
                listOf(ShapeResource.createStaticMesh(mesh))
            return
        }
        // 只做碰撞，不渲染：网格是一直在更新的实时扫描，画出来会闪烁乱动
        val entity = Entity().apply {
            setName("room_collider")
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
        runCatching {
            val boxSize = anchor.boundingBoxSize
            val center = anchor.transform.position
            // 跳过天花板附近：倒挂的水晶看起来像碎片
            val isCeiling = center.y > 1.75f
            if (!isCeiling) {
                val normal = surfaceNormal(boxSize, center)
                val seed = anchor.anchorUUID.hashCode()

                // 成束水晶 Crystal2：一组原色、一组红色，两组至少隔 2m
                // 成束水晶 Crystal2：先放原色那组，成功后在 1.5m 外立刻放红色那组
                if (decorBunches == 0) {
                    val okPlain = plainBunch.place(
                        parent = root,
                        surfacePoint = center,
                        normal = normal,
                        targetHeight = 0.34f,
                        seed = seed,
                    )
                    if (okPlain) {
                        decorBunches++
                        android.util.Log.i("CRYSTAL", "bunch #1 original placed")
                        val tangent = if (kotlin.math.abs(normal.y) > 0.7f) {
                            Vector3(1f, 0f, 0f)
                        } else {
                            Vector3(-normal.z, 0f, normal.x)
                        }
                        val redOk = redBunch.place(
                            parent = root,
                            surfacePoint = center + tangent * 1.5f,
                            normal = normal,
                            targetHeight = 0.30f,
                            seed = seed + 17,
                        )
                        if (redOk) {
                            decorBunches++
                            android.util.Log.i("CRYSTAL", "bunch #2 red placed")
                        } else {
                            android.util.Log.i("CRYSTAL", "red bunch failed")
                        }
                    }
                }

                // 簇与簇之间至少隔 1.5m，避免满屋子都是
                val tooClose = clusterCenters.any { c ->
                    val dx = c.x - center.x
                    val dy = c.y - center.y
                    val dz = c.z - center.z
                    kotlin.math.sqrt(dx * dx + dy * dy + dz * dz) < 1.5f
                }
                if (!tooClose) {
                    val placed = crystals.placeCluster(
                        parent = root,
                        surfacePoint = center,
                        normal = normal,
                        seed = seed,
                    )
                    if (placed > 0) {
                        decorCrystals++
                        clusterCenters.add(center)
                        android.util.Log.i("CRYSTAL", "cluster #${decorCrystals} with $placed crystals normal=$normal")
                    }
                }
            }
        }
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

    private var colorCursor = Random.nextInt(MAGIC_PALETTE.size)
    private var magicTime = 0f

    private val balls = ArrayList<BallEntity>()
    private var lastSpawnNs = 0L
    private var lastFrameNs = 0L
    private var pinchReleased = true

    private var heldBall: BallEntity? = null
    private var palmBall: BallEntity? = null
    private var palmBallLostNs = 0L
    private var graspOffset = Vector3.ZERO
    private var lastHandPos = Vector3.ZERO
    private var handVelocity = Vector3.ZERO
    private var leftPalmLast = Vector3.ZERO
    private var leftPalmSeenNs = 0L
    private var autoDemoNs = 0L
    private var lastLogNs = 0L

    fun step(data: HandTrackingData, deltaTime: Float, ambient: AmbientMagic? = null, bracer: MagicBracer? = null) {
        val now = System.nanoTime()
        val dt = deltaTime.coerceIn(0.001f, 0.1f)
        magicTime += dt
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

        // 1. 左手掌心朝上 -> 球出现在手心中，并随手掌固定移动；等右手来捏取
        if (leftPose != null && leftPalm != null) {
            val palmJoint = leftPose[HandJoint.Index.PALM]
            val wrist = root.convertPositionFrom(leftPose[HandJoint.Index.WRIST].position, null)
            val palmNormal = palmJoint.rotation.rotateVector(Vector3(0f, 1f, 0f))
            val palmUp = palmNormal.y > PALM_UP_DOT
            // 球放在手心正中：从手腕指向掌心的方向上略微前移
            val handDir = (leftPalm - wrist).normalizeSafe()
            val palmCenter = leftPalm + handDir * (BALL_RADIUS * 0.85f)

            val held = palmBall
            if (held == null) {
                if (palmUp && heldBall == null && now - lastSpawnNs > SPAWN_COOLDOWN_NS) {
                    palmBall = spawnBall(at = palmCenter, asPalmHeld = true)
                    lastSpawnNs = now
                    palmBallLostNs = 0L
                }
            } else {
                setBallPosition(held, palmCenter)
                palmBallLostNs = 0L
            }
        } else if (palmBall != null) {
            // 手丢了：0.4 秒后松手，让球自然落下
            if (palmBallLostNs == 0L) palmBallLostNs = now
            if (now - palmBallLostNs > 400_000_000L) {
                palmBall?.let { dropFromPalm(it) }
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
            // 优先抓手心里那颗球
            val inPalm = palmBall?.takeIf {
                distance(positionOf(it) ?: pinchPos, pinchPos) <= 0.20f
            }
            val target = inPalm ?: nearestBall(pinchPos, maxDistance = 0.15f)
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
        ambient?.update(dt, magicTime, palms)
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

        // 手腕护腕跟随
        bracer?.let { b ->
            val wristPose = data.right ?: data.left
            val wristJoint = wristPose?.get(HandJoint.Index.WRIST)
            if (wristJoint != null) {
                val wp = root.convertPositionFrom(wristJoint.position, null)
                val wr = root.convertRotationFrom(wristJoint.rotation, null)
                b.follow(wp, wr)
            }
        }

        // 4. 越界回收
        val it = balls.iterator()
        while (it.hasNext()) {
            val ball = it.next()
            val pos = ball.entity.components[TransformComponent::class.java]?.position ?: continue
            if (pos.length() > 12f || pos.y < -1.5f) {
                if (ball === heldBall) heldBall = null
                if (ball === palmBall) palmBall = null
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
        val pos = positionOf(ball) ?: return
        if (ball === palmBall) palmBall = null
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
        // 放慢投掷速度，给用户反应时间
        val raw = handVelocity * 0.18f
        val v = if (raw.length() > THROW_MAX_SPEED) raw.normalizeSafe() * THROW_MAX_SPEED else raw
        ball.entity.setComponent(PhysicsVelocityComponent(v, Vector3.ZERO))
    }

    /** 手心托着的球直接松手落地。 */
    private fun dropFromPalm(ball: BallEntity) {
        if (ball === palmBall) palmBall = null
        ball.held = false
        ball.entity.components[RigidBodyComponent::class.java]?.apply {
            rigidBodyMode = RigidBodyMode.DYNAMIC
            isAffectedByGravity = true
        }
        ball.entity.setComponent(PhysicsVelocityComponent(Vector3.ZERO, Vector3.ZERO))
    }

    private fun positionOf(ball: BallEntity): Vector3? =
        ball.entity.components[TransformComponent::class.java]?.position

    private fun setBallPosition(ball: BallEntity, position: Vector3) {
        ball.entity.components[TransformComponent::class.java]?.position = position
    }

    private fun pushBall(ball: BallEntity, velocity: Vector3) {
        ball.entity.components[PhysicsVelocityComponent::class.java]?.linearVelocity = velocity
    }

    private fun spawnBall(at: Vector3, asPalmHeld: Boolean = false): BallEntity? {
        if (balls.size >= MAX_BALLS) {
            balls.firstOrNull()?.let {
                it.entity.removeFromParent()
                it.entity.destroy()
                balls.remove(it)
            }
        }
        // 每次取一个与上次不同的魔法色
        colorCursor = (colorCursor + 1 + Random.nextInt(MAGIC_PALETTE.size - 1)) % MAGIC_PALETTE.size
        val color = MAGIC_PALETTE[colorCursor]
        // 只保留球体本身，不加内核光晕/环绕粒子
        val material = glassMaterial(color, 0.22f)
        val mesh = MeshResource.createSphere(BALL_RADIUS)
        val entity = ModelEntity(mesh, material).apply {
            setName("magic_orb")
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
                    rigidBodyMode = if (asPalmHeld) RigidBodyMode.KINEMATIC else RigidBodyMode.DYNAMIC
                    isAffectedByGravity = !asPalmHeld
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
            setComponent(PhysicsVelocityComponent(Vector3.ZERO, Vector3.ZERO))
        }

        root.addChild(entity)
        val created = BallEntity(entity, BALL_RADIUS, held = asPalmHeld)
        balls.add(created)
        lastSpawnNs = System.nanoTime()
        android.util.Log.i("MRBALL", "spawn at=$at palmHeld=$asPalmHeld total=${balls.size}")
        return created
    }

    fun dispose() {
        balls.forEach { runCatching { it.entity.destroy() } }
        balls.clear()
        heldBall = null
        palmBall = null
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
