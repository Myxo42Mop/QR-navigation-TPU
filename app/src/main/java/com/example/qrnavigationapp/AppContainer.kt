package com.example.qrnavigationapp

import android.content.Context
import com.example.qrnavigationapp.ai.GigaChatClient
import com.example.qrnavigationapp.data.CatalogStore
import com.example.qrnavigationapp.data.ChatStore
import com.example.qrnavigationapp.data.SessionStore

class AppContainer(context: Context) {
    val session: SessionStore = SessionStore(context)
    val catalog: CatalogStore = CatalogStore(context, session)
    val chats: ChatStore = ChatStore(context)
    val ai: GigaChatClient = GigaChatClient()
}
