package dev.pebblelog.delivery
import dev.pebblelog.Log

object KotlinConsumer {
    @JvmStatic fun write(tag: String) = Log.i(tag, "kotlin")
}
