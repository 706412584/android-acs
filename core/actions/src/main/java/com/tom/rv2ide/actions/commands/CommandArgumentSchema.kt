/*
 *  This file is part of AndroidIDE.
 *
 *  AndroidIDE is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 *
 *  AndroidIDE is distributed in the hope that it will be useful,
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *  GNU General Public License for more details.
 *
 *  You should have received a copy of the GNU General Public License
 *   along with AndroidIDE.  If not, see <https://www.gnu.org/licenses/>.
 */
package com.tom.rv2ide.actions.commands

/**
 * [CommandParameter] 接受的值的种类。
 *
 * <p>移植自 CoGo 的 `commands/CommandArgumentSchema.kt`。
 */
sealed interface CommandParameterType {

  /** 任意字符串。 */
  data object Text : CommandParameterType

  /** 没有小数部分的整数。 */
  data object WholeNumber : CommandParameterType

  /** 布尔值。 */
  data object Flag : CommandParameterType

  /**
   * 限定在固定集合中的字符串。
   *
   * @property values 允许的字符串集合。
   */
  data class OneOf(val values: Set<String>) : CommandParameterType
}

/**
 * [Command] 的一个具名参数。
 *
 * @property name 参数键名。
 * @property type 接受的值的种类。
 * @property isRequired 参数缺失时是否校验失败。
 */
data class CommandParameter(
    val name: String,
    val type: CommandParameterType,
    val isRequired: Boolean,
)

/** [CommandArgumentSchema.validate] 的结果。 */
sealed interface CommandArgumentValidation {

  /** 输入符合 schema。 */
  data class Valid(val arguments: CommandArguments) : CommandArgumentValidation

  /** 输入不符合 schema；[reason] 指出出错的参数。 */
  data class Invalid(val reason: String) : CommandArgumentValidation
}

/**
 * [Command] 接受的参数，以及对未强类型输入（例如解析后的 JSON）的校验。
 *
 * @property parameters 接受的参数列表。
 */
class CommandArgumentSchema(val parameters: List<CommandParameter>) {

  /**
   * 按本 schema 校验 [raw]。
   *
   * <p>数字可以是任意 [Number]；没有小数部分的被接受为整数并存储为 [Long]。
   */
  fun validate(raw: Map<String, Any?>): CommandArgumentValidation {
    val known = parameters.associateBy { it.name }
    raw.keys.firstOrNull { it !in known }?.let {
      return CommandArgumentValidation.Invalid("Unknown argument '$it'")
    }

    val accepted = mutableMapOf<String, Any>()
    for (parameter in parameters) {
      val value = raw[parameter.name]
      if (value == null) {
        if (parameter.isRequired) {
          return CommandArgumentValidation.Invalid(
              "Missing required argument '${parameter.name}'",
          )
        }
        continue
      }
      val converted =
          convert(parameter.type, value)
              ?: return CommandArgumentValidation.Invalid(
                  "Argument '${parameter.name}' has an invalid value: $value",
              )
      accepted[parameter.name] = converted
    }
    return CommandArgumentValidation.Valid(CommandArguments(accepted))
  }

  private fun convert(type: CommandParameterType, value: Any): Any? =
      when (type) {
        CommandParameterType.Text -> value as? String
        CommandParameterType.Flag -> value as? Boolean
        CommandParameterType.WholeNumber -> (value as? Number)?.let(::toWholeNumber)
        is CommandParameterType.OneOf -> (value as? String)?.takeIf { it in type.values }
      }

  private fun toWholeNumber(number: Number): Long? {
    if (number is Long || number is Int || number is Short || number is Byte) return number.toLong()
    val asDouble = number.toDouble()
    // Double.toLong() 会饱和而不是失败，2^63 是第一个超出 Long.MAX_VALUE 的 double。
    val fitsInLong = asDouble >= -TWO_TO_THE_63 && asDouble < TWO_TO_THE_63
    return if (fitsInLong && asDouble == Math.rint(asDouble)) number.toLong() else null
  }

  companion object {
    /** 不接受任何参数的 schema。 */
    val NONE = CommandArgumentSchema(emptyList())

    private const val TWO_TO_THE_63 = 9.223372036854775808E18
  }
}

/** 已通过 [CommandArgumentSchema.validate] 的参数，按名称读取。 */
class CommandArguments(private val values: Map<String, Any>) {

  /** 返回字符串参数 [name]，缺失时返回 null。 */
  fun text(name: String): String? = values[name] as? String

  /** 返回整数参数 [name]，缺失时返回 null。 */
  fun wholeNumber(name: String): Long? = values[name] as? Long

  /** 返回布尔参数 [name]，缺失时返回 null。 */
  fun flag(name: String): Boolean? = values[name] as? Boolean

  companion object {
    /** 无参数。 */
    val EMPTY = CommandArguments(emptyMap())
  }
}
