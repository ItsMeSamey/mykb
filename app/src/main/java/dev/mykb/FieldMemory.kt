package dev.mykb

import android.content.SharedPreferences
import org.json.JSONObject

// Structured field values stay on this device, outside word training and sync.
internal object FieldMemory {
    private fun read(p:SharedPreferences)=JSONObject(p.getString("fieldMemory","{}")!!)
    fun observe(p:SharedPreferences,kind:String,app:String,value:String){
        val text=value.trim()
        if(text.length !in 4..159 || text.any(Char::isISOControl))return
        if(kind=="email" && !android.util.Patterns.EMAIL_ADDRESS.matcher(text).matches())return
        if(kind=="address" && (!text.any(Char::isLetter) || !text.contains(' ')))return
        val data=read(p)
        val values=data.optJSONObject(kind) ?: JSONObject()
        val counts=values.optJSONObject(text) ?: JSONObject()
        counts.put(app,counts.optInt(app)+1)
        values.put(text,counts)
        p.edit().putString("fieldMemory",data.put(kind,values).toString()).apply()
    }
    fun suggest(p:SharedPreferences,kind:String,app:String,prefix:String):List<String>{
        val values=read(p).optJSONObject(kind) ?: return emptyList()
        return topFieldMatches(values.keys(),prefix){text->
            val counts=values.getJSONObject(text)
            val keys=counts.keys()
            var total=0
            while(keys.hasNext())total+=counts.optInt(keys.next())
            total+3*counts.optInt(app)
        }
    }
}
