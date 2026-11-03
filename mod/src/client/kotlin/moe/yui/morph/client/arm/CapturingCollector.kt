package moe.yui.morph.client.arm

import net.minecraft.client.model.Model
import net.minecraft.client.renderer.SubmitNodeCollector
import net.minecraft.client.renderer.rendertype.RenderType
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Method
import java.lang.reflect.Proxy

/**
 * 只记录、不渲染的 collector：让实体 renderer 照常走一遍 `submit()`，
 * 记下它实际提交的模型（变种 / 幼体模型、贴图、染色、各个图层），用来画第一人称手臂。
 *
 * 只关心模型；名字牌、阴影、物品、方块等全部丢弃。装备（盔甲、鞍、鞘翅）在
 * `EquipmentLayerRendererMixin` 里直接跳过，和原版第一人称手不显示盔甲一致。
 *
 * `SubmitNodeCollector` 的方法在每个 MC 版本都不一样（参数、增删），所以用动态代理实现，不逐个写：
 * - 抽象的 `submitModel(model, state, pose, renderType, light, overlay, tint, uv/sprite, …)` → 记录
 * - 默认方法 → 交给接口自己的默认实现（它们最终会转到上面的抽象方法，例如按贴图选 RenderType 的那个重载）
 * - `order()` → 返回自己
 * - 其他 → 丢弃（全部是 void）
 */
class CapturingCollector : InvocationHandler {
    /** [uv] 是 26.3 的 `UvMapping`，之前版本是 `TextureAtlasSprite`，提交时原样传回。 */
    class Entry(val model: Model<*>, val renderType: RenderType, val tint: Int, val uv: Any?)

    val entries = ArrayList<Entry>()

    val collector: SubmitNodeCollector = Proxy.newProxyInstance(
        SubmitNodeCollector::class.java.classLoader, arrayOf(SubmitNodeCollector::class.java), this,
    ) as SubmitNodeCollector

    override fun invoke(proxy: Any, method: Method, args: Array<out Any?>?): Any? {
        val a = args ?: emptyArray()
        when {
            method.declaringClass == Any::class.java -> return when (method.name) {
                "equals" -> proxy === a[0]
                "hashCode" -> System.identityHashCode(proxy)
                else -> "CapturingCollector"
            }
            method.isDefault -> return InvocationHandler.invokeDefault(proxy, method, *a)
            method.name == "order" -> return proxy
            method.name == "submitModel" -> {
                val model = a.getOrNull(0) as? Model<*>
                val renderType = a.getOrNull(3) as? RenderType
                val tint = a.getOrNull(6) as? Int
                if (model != null && renderType != null && tint != null) entries += Entry(model, renderType, tint, a.getOrNull(7))
            }
        }
        return null
    }

    companion object {
        /** 这个 collector 是不是正在捕获手臂（由 Mixin 调用）。 */
        @JvmStatic
        fun isCapturing(collector: Any): Boolean =
            Proxy.isProxyClass(collector.javaClass) && Proxy.getInvocationHandler(collector) is CapturingCollector
    }
}
