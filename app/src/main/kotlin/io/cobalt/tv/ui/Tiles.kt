package io.cobalt.tv.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import io.cobalt.stalker.Channel
import io.cobalt.tv.ActiveSession
import io.cobalt.tv.browse.CategoryEntry
import io.cobalt.tv.browse.CategoryShelf
import io.cobalt.tv.browse.Still
import io.cobalt.tv.browse.Tiles
import io.cobalt.tv.ui.components.ButtonStyle
import io.cobalt.tv.ui.components.CobaltButton
import io.cobalt.tv.ui.components.CobaltSurface
import io.cobalt.tv.ui.components.Glyph
import io.cobalt.tv.ui.components.Icon
import io.cobalt.tv.ui.components.ProgressLine
import io.cobalt.tv.ui.theme.Cobalt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A tile is at least this wide: two across on a phone held upright, more on its side. */
val TileWidth: Dp = 150.dp

/** The hues the tiles of categories are tinted with, one to each of [Tiles.TINTS]; the web app's are the same. */
private val TileHues = floatArrayOf(218f, 262f, 300f, 338f, 14f, 38f, 150f, 188f)

private val TileShape = RoundedCornerShape(14.dp)

/**
 * A phone's way into a list with categories: a wall of tiles, one to a
 * category, the ones that are always there first, then the pinned, then the
 * rest. A tap opens one ([onChoose]); a long press pins or unpins it
 * ([onPin]); "Pin & hide" opens the whole list to set out ([onEdit]).
 */
@Composable
fun CategoryWall(
    title: String,
    shelf: CategoryShelf,
    selectedId: String?,
    onChoose: (String) -> Unit,
    onPin: (CategoryEntry) -> Unit,
    onEdit: () -> Unit,
    modifier: Modifier = Modifier,
    /** What to say while there are no categories to show yet. */
    waiting: String? = null,
    /** A still for a category's tile, by its id: what was watched last in it. */
    stills: Map<String, Still> = emptyMap(),
) {
    Column(modifier) {
        val shown = shelf.shown.size
        ListHeading(title, if (shown == 1) "1 category" else "$shown categories", Modifier.padding(top = 8.dp)) {
            CobaltButton("Pin & hide", onClick = onEdit, style = ButtonStyle.Ghost, compact = true)
        }
        LazyVerticalGrid(
            columns = GridCells.Adaptive(TileWidth),
            modifier = Modifier.weight(1f).fillMaxWidth().padding(top = 6.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = PaddingValues(vertical = 6.dp),
        ) {
            items(shelf.shown, key = { it.id }) { entry ->
                CategoryTile(
                    entry,
                    pinned = shelf.isPinned(entry.id),
                    selected = entry.id == selectedId,
                    still = stills[entry.id],
                    onClick = { onChoose(entry.id) },
                    onLongClick = if (shelf.isFixed(entry.id)) null else ({ onPin(entry) }),
                )
            }
            if (shelf.shown.isEmpty() && waiting != null) {
                item(key = "cobalt:waiting", span = { GridItemSpan(maxLineSpan) }) { Text(waiting, style = Cobalt.Small, modifier = Modifier.padding(12.dp)) }
            }
            if (shelf.hidden.isNotEmpty()) {
                item(key = "cobalt:hidden", span = { GridItemSpan(maxLineSpan) }) {
                    Text("${shelf.hidden.size} hidden", style = Cobalt.Small, modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp))
                }
            }
        }
    }
}

/**
 * The picture [still] is, filling [modifier] and cropped to it; nothing
 * until it has been read, or if it cannot be.
 */
@Composable
fun StillPicture(still: Still, describes: String, modifier: Modifier = Modifier) {
    val picture by produceState<ImageBitmap?>(null, still) {
        value = withContext(Dispatchers.IO) { BitmapFactory.decodeFile(still.file.path)?.asImageBitmap() }
    }
    picture?.let { Image(it, contentDescription = describes, contentScale = ContentScale.Crop, modifier = modifier) }
}

/** One category: its monogram on its own colour, or a still of what was watched last in it; how much it holds, and its name. */
@Composable
private fun CategoryTile(entry: CategoryEntry, pinned: Boolean, selected: Boolean, still: Still?, onClick: () -> Unit, onLongClick: (() -> Unit)?) {
    val hue = TileHues[Tiles.tint(entry.title)]
    CobaltSurface(
        onClick = onClick,
        onLongClick = onLongClick,
        modifier = Modifier.fillMaxWidth(),
        shape = TileShape,
        container = Cobalt.Raised,
        border = if (selected) Cobalt.AccentBright else Color.hsl(hue, 0.45f, 0.30f),
        focusedScale = 1.03f,
    ) {
        Box(Modifier.fillMaxWidth().background(Brush.linearGradient(listOf(Color.hsl(hue, 0.60f, 0.23f), Cobalt.Raised)))) {
            if (still != null) {
                StillPicture(still, "Last watched in ${entry.title}", Modifier.matchParentSize())
                // Dimmed towards the name, which is read over it.
                Box(Modifier.matchParentSize().background(Brush.verticalGradient(listOf(Color(0x59030824), Color(0x00030824), Color(0xE0030824)))))
            }
            Column(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 104.dp)
                    .padding(12.dp),
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                    Box(
                        Modifier.size(40.dp).clip(RoundedCornerShape(11.dp)).background(if (still == null) Color.hsl(hue, 0.55f, 0.38f) else Color.Transparent),
                        contentAlignment = Alignment.Center,
                    ) {
                        val mark = Tiles.monogram(entry.title)
                        if (still != null) Unit
                        else if (mark.isEmpty()) Icon(Glyph.GRID, size = 18.dp, tint = Cobalt.Text)
                        else Text(mark, fontSize = 16.sp, fontWeight = FontWeight.Bold, color = Cobalt.Text, maxLines = 1)
                    }
                    Box(Modifier.weight(1f))
                    entry.count?.let {
                        Text(
                            it.toString(),
                            fontSize = 12.sp,
                            fontFamily = FontFamily.Monospace,
                            color = Cobalt.Text,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.clip(RoundedCornerShape(10.dp)).background(Color(0x73030824)).padding(horizontal = 8.dp, vertical = 1.dp),
                        )
                    }
                }
                Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (pinned) Icon(Glyph.PIN, size = 12.dp, tint = Cobalt.AccentBright)
                    Text(entry.title, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

/** The way back from a category to the wall of them: the category's name behind an arrow. */
@Composable
fun BackToCategories(title: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    CobaltSurface(
        onClick = onClick,
        modifier = modifier.semantics { contentDescription = "Back to categories" },
        shape = RoundedCornerShape(20.dp),
        container = Cobalt.Raised,
        focusedScale = 1.03f,
    ) {
        Row(
            Modifier.heightIn(min = 40.dp).padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(Glyph.BACK, size = 14.dp, tint = Cobalt.Text)
            Text(title, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** A button that is only a drawn mark, [describes] saying what it does. */
@Composable
fun GlyphButton(glyph: Glyph, describes: String, onClick: () -> Unit) {
    CobaltSurface(onClick = onClick, modifier = Modifier.semantics { contentDescription = describes }, container = Cobalt.Raised) {
        Icon(glyph, Modifier.padding(horizontal = 11.dp, vertical = 11.dp), size = 18.dp)
    }
}

/**
 * One channel as a tile: its logo, with its number in one corner and the
 * star that makes it a favourite in the other; under it the name, and what
 * is on now with how far through it is.
 */
@Composable
fun ChannelTile(
    channel: Channel,
    session: ActiveSession,
    playing: Boolean,
    favourite: Boolean,
    now: Long,
    modifier: Modifier,
    onClick: () -> Unit,
    onFavourite: () -> Unit,
    /** What the channel was showing when it was watched last, in place of its logo. */
    still: Still? = null,
) {
    val guide = rememberGuide(session, channel.id)
    val current = guide?.firstOrNull { it.startMillis <= now && now < it.endMillis }
    CobaltSurface(
        onClick = onClick,
        onLongClick = onFavourite,
        modifier = modifier.fillMaxWidth(),
        shape = TileShape,
        container = if (playing) Cobalt.Raised else Cobalt.Surface,
        border = if (playing) Cobalt.AccentBright else Cobalt.Border,
        focusedScale = 1.03f,
    ) {
        Column(Modifier.fillMaxWidth().padding(8.dp)) {
            Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f)) {
                if (still != null) {
                    Box(Modifier.fillMaxSize().clip(RoundedCornerShape(6.dp)).background(Color(0x14FFFFFF))) {
                        StillPicture(still, "Last watched on ${channel.name}", Modifier.fillMaxSize())
                    }
                } else {
                    ChannelLogo(channel, Modifier.fillMaxSize())
                }
                Text(
                    channel.number.toString(),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    color = if (playing) Cobalt.AccentBright else Cobalt.Text,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.align(Alignment.TopStart).padding(6.dp).clip(RoundedCornerShape(6.dp)).background(Color(0xCC030824)).padding(horizontal = 6.dp),
                )
                // A finger has no Hold OK to find: the star is the button, as big as a thumb.
                Box(
                    Modifier
                        .align(Alignment.TopEnd)
                        .size(44.dp)
                        .semantics { contentDescription = if (favourite) "Take ${channel.name} out of favourites" else "Add ${channel.name} to favourites" }
                        .clickable(onClick = onFavourite),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("★", fontSize = 20.sp, color = if (favourite) Cobalt.Warn else Cobalt.Faint)
                }
            }
            Text(channel.name, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 7.dp))
            Text(current?.title ?: " ", style = Cobalt.Small, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (current != null) ProgressLine(current.progress(now), Modifier.fillMaxWidth().padding(top = 5.dp), height = 3.dp)
            else Box(Modifier.padding(top = 5.dp).heightIn(min = 3.dp))
        }
    }
}
