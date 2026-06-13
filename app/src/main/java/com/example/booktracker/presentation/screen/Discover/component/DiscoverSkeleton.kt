package com.example.booktracker.presentation.screen.Discover.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.example.booktracker.presentation.component.shimmer

/** Placeholder list shown while Discover loads its first page. Mirrors [SeriesListItem]'s layout. */
@Composable
fun DiscoverSkeleton(itemCount: Int = 8) {
    Column(modifier = Modifier.fillMaxWidth()) {
        repeat(itemCount) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Leading cover thumbnail.
                Spacer(modifier = Modifier.size(72.dp).shimmer(RoundedCornerShape(8.dp)))

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    // Title line (wide) + a shorter second line.
                    Spacer(modifier = Modifier.fillMaxWidth(0.8f).height(16.dp).shimmer())
                    Spacer(modifier = Modifier.fillMaxWidth(0.5f).height(12.dp).shimmer())
                }

                // Trailing follow icon.
                Spacer(modifier = Modifier.size(28.dp).shimmer(RoundedCornerShape(6.dp)))
            }
        }
    }
}
