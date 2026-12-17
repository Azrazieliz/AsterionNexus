package com.asterion.nexus

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/** The owner decides the palette, position, size and change of radiance.
 * A camera or scene is never attributed to the original photograph. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun NexusVisualLightEditor(draft: NexusPersonalVisualDraft, idle: Boolean, reserve: () -> Unit) {
    val crop = checkNotNull(draft.crop)
    val palette = checkNotNull(draft.pixels)
    val sky = draft.ambient
    val lamp = draft.lamp
    val first = draft.from
    val last = draft.to
    val brighten = draft.brighten
    val canPlace = sky != null && lamp != null
    val proposed = if (sky != null && lamp != null && first != null && last != null && brighten != null)
        NexusVisualLight(sky, lamp, first, last, brighten) else null
    val sample = remember(crop, palette, proposed) {
        proposed?.let { light ->
            try { Result.success(light.study(crop, palette)) }
            catch (e: IllegalArgumentException) { Result.failure<NexusVisualLesson.Teaching>(e) }
        }
    }
    val lesson = sample?.getOrNull()
    val error = sample?.exceptionOrNull() as? NexusVisualLesson.Problem
    Text(when {
        sky == null -> "Choose a background color by tapping your picture."
        lamp == null -> "Tap a different color for your light."
        first == null -> "The photo is now set aside. Mark one corner of the light on this virtual canvas."
        last == null -> "Tap the opposite corner, leaving some background around your panel."
        brighten == null -> "Choose whether to brighten or dim your panel."
        error != null -> error.message.orEmpty()
        lesson == null -> "The light setup couldn’t be prepared. Mark new corners."
        else -> "Review your virtual light. Only the panel changes; the background is protected."
    })
    if (sky != null) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(Modifier.size(26.dp).background(Color(palette[sky]), CircleShape))
            Text("Background", style = MaterialTheme.typography.labelMedium)
            if (lamp != null) {
                Box(Modifier.size(26.dp).background(Color(palette[lamp]), CircleShape))
                Text("Light", style = MaterialTheme.typography.labelMedium)
            }
        }
    }
    val canvas = remember(crop, palette, sky, lamp, first, last) {
        if (sky == null || lamp == null) palette else IntArray(palette.size) { i ->
            val inside = first != null && last != null &&
                i % crop.width in minOf(first % crop.width, last % crop.width)..maxOf(first % crop.width, last % crop.width) &&
                i / crop.width in minOf(first / crop.width, last / crop.width)..maxOf(first / crop.width, last / crop.width)
            palette[if (inside) lamp else sky]
        }
    }
    if (lesson != null) {
        Text("Virtual exposures · ${crop.width} × ${crop.height} lesson grid",
            style = MaterialTheme.typography.bodySmall)
        NexusVisualLessonPair(crop, lesson.pair)
    } else {
        Text(if (canPlace) "Virtual panel · ${crop.width} × ${crop.height} lesson grid"
             else "Palette detail · ${crop.width} × ${crop.height} original pixels",
            style = MaterialTheme.typography.bodySmall)
        val label = when {
            sky == null -> "Select the background color"
            lamp == null -> "Select the light color"
            first == null || last != null -> "Select the panel’s first corner"
            else -> "Select the panel’s opposite corner"
        }
        NexusVisualLessonPixels(crop, canvas, label,
            Modifier.fillMaxWidth(), point = if (canPlace) first.takeIf { last == null } else sky) { selected ->
            draft.status = ""
            when {
                !canPlace && palette[selected] ushr 24 != 255 -> draft.status = "Choose an opaque swatch."
                sky == null -> draft.ambient = selected
                lamp == null && palette[sky] == palette[selected] -> draft.status = "Choose a different light color."
                lamp == null -> draft.lamp = selected
                first == null || last != null -> { draft.from = selected; draft.to = null }
                first != selected -> draft.to = selected
                else -> draft.status = "Choose a different pixel for the opposite corner."
            }
        }
    }
    if (last != null) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            FilterChip(brighten == true, { draft.brighten = true }, { Text("Brighten") })
            FilterChip(brighten == false, { draft.brighten = false }, { Text("Dim") })
        }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        TextButton(onClick = { draft.page = VisualLessonStep.DETAIL; draft.status = "" }) { Text("Inspect or move palette") }
        if (sky != null) TextButton(onClick = {
            draft.ambient = null; draft.lamp = null; draft.from = null; draft.to = null
            draft.brighten = null; draft.status = ""
        }) { Text("New colors") }
        if (first != null) TextButton(onClick = {
            draft.from = null; draft.to = null; draft.brighten = null; draft.status = ""
        }) { Text("Move panel") }
    }
    if (lesson != null) VisualReserveActions(draft, NexusVisualIntake.Profile.RADIOMETRIC, idle, reserve)
}
