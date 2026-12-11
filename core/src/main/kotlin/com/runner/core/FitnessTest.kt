package com.runner.core

/** 군 체력검정 3km 달리기 등급 기준 시간(초). 만 25세 이하 남성 기준. 연령·성별·군마다 다르니 부대 기준을 확인한다. */
object FitnessTest {
    data class Grade(val label: String, val sec: Long)

    val grades = listOf(
        Grade("특급", 12 * 60 + 30L),
        Grade("1급", 13 * 60 + 32L),
        Grade("2급", 14 * 60 + 34L),
        Grade("3급", 15 * 60 + 36L),
    )
}
