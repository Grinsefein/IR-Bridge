package com.example.routine

/**
 * Exakter, ungeglätteter 12-Routinen-Weihnachts-/Abwesenheitsplan des Nutzers.
 * Alle Uhrzeiten, Wochentage, Jitter-Werte, Wahrscheinlichkeiten, Pausen und
 * Wiederholungen werden 1:1 ohne Rundung übernommen.
 */
object XmasPresetPlan {

    const val PROFILE_NAME = "X-Mas"

    val JSON_CONTENT: String = """
{
  "profile": "X-Mas",
  "routines": [
    {
      "name": "Morgen-Kurzcheck",
      "enabled": true,
      "hour": 10,
      "minute": 30,
      "days": ["Mo", "Mi", "Fr"],
      "interval_minutes": 0,
      "jitter_minutes": 55,
      "execution_chance": 40,
      "steps": [
        { "button": "An", "delay_seconds": 2, "delay_jitter_percent": 0, "repeat": 2 },
        { "button": "Dunkel", "delay_minutes": 15, "delay_jitter_percent": 60, "repeat": 1 },
        { "button": "Aus", "delay_ms": 0, "repeat": 2 }
      ]
    },
    {
      "name": "Mittags-Deko",
      "enabled": true,
      "hour": 13,
      "minute": 10,
      "days": ["Di", "Do", "Sa"],
      "interval_minutes": 0,
      "jitter_minutes": 60,
      "execution_chance": 45,
      "steps": [
        { "button": "An", "delay_seconds": 2, "delay_jitter_percent": 0, "repeat": 2 },
        { "button": "Fade", "delay_minutes": 30, "delay_jitter_percent": 60, "repeat": 1 },
        { "button": "Aus", "delay_ms": 0, "repeat": 2 }
      ]
    },
    {
      "name": "Nachmittag-Chill",
      "enabled": true,
      "hour": 14,
      "minute": 30,
      "days": ["Fr", "So"],
      "interval_minutes": 0,
      "jitter_minutes": 45,
      "execution_chance": 55,
      "steps": [
        { "button": "An", "delay_seconds": 2, "delay_jitter_percent": 0, "repeat": 2 },
        { "button": "Grun", "delay_minutes": 45, "delay_jitter_percent": 55, "repeat": 1 },
        { "button": "Aus", "delay_ms": 0, "repeat": 2 }
      ]
    },
    {
      "name": "Abend-MoMi",
      "enabled": true,
      "hour": 17,
      "minute": 20,
      "days": ["Mo", "Mi"],
      "interval_minutes": 0,
      "jitter_minutes": 50,
      "execution_chance": 70,
      "steps": [
        { "button": "An", "delay_seconds": 2, "delay_jitter_percent": 0, "repeat": 2 },
        { "button": "Blau", "delay_minutes": 65, "delay_jitter_percent": 55, "repeat": 1 },
        { "button": "Fade", "delay_minutes": 35, "delay_jitter_percent": 60, "repeat": 1 },
        { "button": "Aus", "delay_ms": 0, "repeat": 2 }
      ]
    },
    {
      "name": "Abend-DiDo",
      "enabled": true,
      "hour": 18,
      "minute": 0,
      "days": ["Di", "Do"],
      "interval_minutes": 0,
      "jitter_minutes": 60,
      "execution_chance": 65,
      "steps": [
        { "button": "An", "delay_seconds": 2, "delay_jitter_percent": 0, "repeat": 2 },
        { "button": "Grun", "delay_minutes": 50, "delay_jitter_percent": 60, "repeat": 1 },
        { "button": "Dunkel", "delay_minutes": 30, "delay_jitter_percent": 50, "repeat": 1 },
        { "button": "Aus", "delay_ms": 0, "repeat": 2 }
      ]
    },
    {
      "name": "Abend-Freitag",
      "enabled": true,
      "hour": 17,
      "minute": 25,
      "days": ["Fr"],
      "interval_minutes": 0,
      "jitter_minutes": 45,
      "execution_chance": 75,
      "steps": [
        { "button": "An", "delay_seconds": 2, "delay_jitter_percent": 0, "repeat": 2 },
        { "button": "Fade", "delay_minutes": 40, "delay_jitter_percent": 60, "repeat": 1 },
        { "button": "Grun", "delay_minutes": 45, "delay_jitter_percent": 55, "repeat": 1 },
        { "button": "Aus", "delay_ms": 0, "repeat": 2 }
      ]
    },
    {
      "name": "Abend-SaSo",
      "enabled": true,
      "hour": 17,
      "minute": 35,
      "days": ["Sa", "So"],
      "interval_minutes": 0,
      "jitter_minutes": 55,
      "execution_chance": 70,
      "steps": [
        { "button": "An", "delay_seconds": 2, "delay_jitter_percent": 0, "repeat": 2 },
        { "button": "Blau", "delay_minutes": 55, "delay_jitter_percent": 55, "repeat": 1 },
        { "button": "Dunkel", "delay_minutes": 35, "delay_jitter_percent": 60, "repeat": 1 },
        { "button": "Aus", "delay_ms": 0, "repeat": 2 }
      ]
    },
    {
      "name": "Nacht-MoDo",
      "enabled": true,
      "hour": 22,
      "minute": 15,
      "days": ["Mo", "Do"],
      "interval_minutes": 0,
      "jitter_minutes": 55,
      "execution_chance": 90,
      "steps": [
        { "button": "An", "delay_seconds": 2, "delay_jitter_percent": 0, "repeat": 2 },
        { "button": "Grun", "delay_minutes": 50, "delay_jitter_percent": 60, "repeat": 1 },
        { "button": "Blau", "delay_minutes": 65, "delay_jitter_percent": 55, "repeat": 1 },
        { "button": "Dunkel", "delay_minutes": 40, "delay_jitter_percent": 60, "repeat": 1 },
        { "button": "Aus", "delay_ms": 0, "repeat": 2 }
      ]
    },
    {
      "name": "Nacht-DiMi",
      "enabled": true,
      "hour": 22,
      "minute": 30,
      "days": ["Di", "Mi"],
      "interval_minutes": 0,
      "jitter_minutes": 60,
      "execution_chance": 85,
      "steps": [
        { "button": "An", "delay_seconds": 2, "delay_jitter_percent": 0, "repeat": 2 },
        { "button": "Fade", "delay_minutes": 40, "delay_jitter_percent": 60, "repeat": 1 },
        { "button": "Dunkel", "delay_minutes": 75, "delay_jitter_percent": 55, "repeat": 1 },
        { "button": "Aus", "delay_ms": 0, "repeat": 2 }
      ]
    },
    {
      "name": "Nacht-FrSa",
      "enabled": true,
      "hour": 22,
      "minute": 10,
      "days": ["Fr", "Sa"],
      "interval_minutes": 0,
      "jitter_minutes": 60,
      "execution_chance": 95,
      "steps": [
        { "button": "An", "delay_seconds": 2, "delay_jitter_percent": 0, "repeat": 2 },
        { "button": "Blau", "delay_minutes": 70, "delay_jitter_percent": 55, "repeat": 1 },
        { "button": "Fade", "delay_minutes": 35, "delay_jitter_percent": 60, "repeat": 1 },
        { "button": "Grun", "delay_minutes": 50, "delay_jitter_percent": 60, "repeat": 1 },
        { "button": "Dunkel", "delay_minutes": 45, "delay_jitter_percent": 60, "repeat": 1 },
        { "button": "Aus", "delay_ms": 0, "repeat": 2 }
      ]
    },
    {
      "name": "Nacht-Sonntag",
      "enabled": true,
      "hour": 22,
      "minute": 0,
      "days": ["So"],
      "interval_minutes": 0,
      "jitter_minutes": 55,
      "execution_chance": 90,
      "steps": [
        { "button": "An", "delay_seconds": 2, "delay_jitter_percent": 0, "repeat": 2 },
        { "button": "Blau", "delay_minutes": 80, "delay_jitter_percent": 55, "repeat": 1 },
        { "button": "Dunkel", "delay_minutes": 55, "delay_jitter_percent": 60, "repeat": 1 },
        { "button": "Aus", "delay_ms": 0, "repeat": 2 }
      ]
    },
    {
      "name": "Nacht-Snack-Check",
      "enabled": true,
      "hour": 4,
      "minute": 35,
      "days": ["Mo", "Di", "Mi", "Do"],
      "interval_minutes": 0,
      "jitter_minutes": 40,
      "execution_chance": 30,
      "steps": [
        { "button": "An", "delay_seconds": 2, "delay_jitter_percent": 0, "repeat": 2 },
        { "button": "Dunkel", "delay_minutes": 14, "delay_jitter_percent": 50, "repeat": 1 },
        { "button": "Aus", "delay_ms": 0, "repeat": 2 }
      ]
    }
  ]
}
""".trimIndent()
}
