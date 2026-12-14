package com.example.galleryai1

import android.net.Uri
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide

/** "앨범"/"컬렉션" 탭의 카드 그리드(표지 + 이름 + 사진 수). 카드를 누르면 [onClick]. */
class LibraryGroupAdapter(
    private val groups: List<LibraryGroup>,
    private val onClick: (LibraryGroup) -> Unit
) : RecyclerView.Adapter<LibraryGroupAdapter.Holder>() {

    class Holder(view: View) : RecyclerView.ViewHolder(view) {
        val cover: ImageView = view.findViewById(R.id.ivAlbumCover)
        val title: TextView = view.findViewById(R.id.tvAlbumTitle)
        val count: TextView = view.findViewById(R.id.tvAlbumCount)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
        Holder(LayoutInflater.from(parent.context).inflate(R.layout.item_album, parent, false))

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val group = groups[position]
        holder.title.text = group.title
        holder.count.text = "${group.count}장"
        val cover = group.coverUri
        if (cover != null) {
            Glide.with(holder.itemView.context).load(Uri.parse(cover)).centerCrop().into(holder.cover)
        } else {
            holder.cover.setImageDrawable(null)
        }
        holder.itemView.setOnClickListener { onClick(group) }
    }

    override fun getItemCount(): Int = groups.size
}
