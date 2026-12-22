package com.andrerinas.openheadunit.vehicle

import android.car.Car
import android.car.hardware.property.CarPropertyManager
import android.content.Context
import com.andrerinas.openheadunit.utils.AppLog
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.util.Locale

internal object VehicleValues {
    val known = linkedMapOf(
        0x2161057f to "胎压", 0x2560051f to "空调设定温度", 0x2140051b to "空调电源",
        0x21400517 to "空调制冷", 0x21400515 to "自动空调", 0x2140051a to "循环模式",
        0x21400516 to "双区模式", 0x214005fe to "空调 PM2.5", 0x21600620 to "电量",
        0x21400633 to "续航", 0x2160064d to "车速", 0x21600658 to "总里程",
        0x21600667 to "总里程（备用）", 0x214006b0 to "距保养", 0x2140062a to "驾驶模式",
        0x25400567 to "座椅加热", 0x25400566 to "座椅通风"
    )
    private val wheels = listOf("左前", "右前", "左后", "右后")

    fun format(id: Int, value: Any): String {
        if (value.javaClass.isArray) {
            val n = java.lang.reflect.Array.getLength(value)
            val data = List(n) { java.lang.reflect.Array.get(value, it) }
            if (id == 0x2161057f && n == 4) return data.mapIndexed { i, v ->
                val kpa = (v as? Number)?.toDouble()
                wheels[i] + "胎压　" + if (kpa != null && kpa.isFinite() && kpa > 0)
                    String.format(Locale.ROOT, "%.2f bar（%.1f kPa）", kpa / 100, kpa)
                else "无有效值（$v）"
            }.joinToString("\n")
            return data.joinToString(prefix = "[", postfix = "]")
        }
        if (value is Boolean) return if (value) "开启" else "关闭"
        if (value !is Number) return value.toString()
        return when (id) {
            0x2560051f -> "$value ℃"
            0x214005fe -> "$value μg/m³"
            0x21600620 -> "$value %"
            0x21400633, 0x21600658, 0x21600667, 0x214006b0 -> "$value km"
            0x2160064d -> "$value km/h"
            0x2140051b, 0x21400517, 0x21400515 -> when (value.toInt()) {
                0 -> "关闭"
                1 -> "开启"
                else -> value.toString()
            }
            0x2140062a -> mapOf(1 to "经济", 2 to "运动", 3 to "舒适")[value.toInt()] ?: value.toString()
            else -> value.toString()
        }
    }
}

object NetaVhalReader {
    suspend fun read(context: Context, export: Boolean): String = try {
        CarSnapshot.read(context, export)
    } catch (e: LinkageError) {
        "车机车辆接口不可用（${e.javaClass.simpleName}）"
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        "车辆服务读取失败（${e.javaClass.simpleName}）"
    }
}

private object CarSnapshot {
    private fun error(e: Exception) = when (e) {
        is SecurityException -> "权限不足"
        is IllegalArgumentException -> "属性或区域不支持"
        else -> e.javaClass.simpleName
    }

    suspend fun read(context: Context, export: Boolean): String {
        val car = Car.createCar(context) ?: return "车辆服务未连接"
        try {
            val mgr = car.getCarManager(Car.PROPERTY_SERVICE) as? CarPropertyManager
                ?: return "车辆属性服务不可用"
            val rows = mutableListOf<String>()
            val known = VehicleValues.known
            val fallback = known.keys.associateWith { if (it == 0x2560051f) intArrayOf(1,4) else intArrayOf(0) }
            val areas = fallback.toMutableMap()
            val types = mutableMapOf<Int,String>()
            val writeOnly = mutableSetOf<Int>()
            val enumeration = try {
                val configs = mgr.propertyList
                for (config in configs) {
                    val id = config.propertyId
                    if ((config.access and 1) == 0) {
                        writeOnly.add(id)
                        continue
                    }
                    areas[id] = config.areaIds.takeIf { it.isNotEmpty() } ?: intArrayOf(0)
                    types[id] = config.propertyType.simpleName
                }
                "系统列出 ${configs.size} 项，跳过不可读 ${writeOnly.size} 项"
            } catch (e: Exception) {
                "枚举失败（${error(e)}），仅检查已知属性"
            }
            val names = runCatching {
                Class.forName("android.car.VehiclePropertyIds").fields.filter {
                    it.type == Integer.TYPE && java.lang.reflect.Modifier.isStatic(it.modifiers)
                }.associate { it.getInt(null) to it.name }
            }.getOrDefault(emptyMap())
            var ok = 0
            var count = 0
            val readable = mutableSetOf<Int>()
            var extra = false
            for (id in areas.keys - writeOnly) {
                if (id !in known && !extra) {
                    extra = true
                    rows.add("其他车辆属性")
                }
                val hex = "0x%08X".format(id)
                for (area in areas.getValue(id).distinct()) {
                    currentCoroutineContext().ensureActive()
                    count++
                    val zone = when {
                        area == 0 -> ""
                        id == 0x2560051f && area == 1 -> "（主驾）"
                        id == 0x2560051f && area == 4 -> "（副驾）"
                        else -> "（区域 0x${area.toString(16)}）"
                    }
                    val label = known[id] ?: "${names[id] ?: "车辆属性"} $hex ${types[id].orEmpty()}"
                    val result = try {
                        val prop = mgr.getProperty<Any>(id, area)
                        val value = prop?.value
                        when {
                            prop == null -> "未返回数据"
                            prop.status != 0 -> "暂不可用（状态 ${prop.status}）"
                            value == null -> "无数据"
                            else -> {
                                ok++
                                readable.add(id)
                                if (export && id !in known) "已读取（原值仅在车机显示）"
                                else VehicleValues.format(id,value)
                            }
                        }
                    } catch (e: Exception) {
                        error(e)
                    }
                    rows.add(if (id == 0x2161057f && result.startsWith("左前")) result else "$label$zone　$result")
                }
            }
            val summary = "$enumeration，成功读取 ${readable.size} 项，区域读数 $ok/$count"
            AppLog.i("VHAL $summary")
            return "车辆服务　已连接\n$summary\n" + rows.joinToString("\n")
        } finally {
            runCatching { car.disconnect() }
        }
    }
}
