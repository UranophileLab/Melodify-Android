package dev.melodify.uranophilelab.network.utility

import android.os.Handler
import android.os.Looper
import android.util.Log
import com.google.gson.Gson
import okhttp3.Call
import okhttp3.Callback
import okhttp3.FormBody
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit

class RequestNetworkController {
    @Volatile
    protected var client: OkHttpClient? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    private fun getOkHttpClient(): OkHttpClient {
        client?.let { return it }
        return synchronized(this) {
            client ?: OkHttpClient.Builder()
                .connectTimeout(SOCKET_TIMEOUT.toLong(), TimeUnit.MILLISECONDS)
                .readTimeout(READ_TIMEOUT.toLong(), TimeUnit.MILLISECONDS)
                .writeTimeout(READ_TIMEOUT.toLong(), TimeUnit.MILLISECONDS)
                .build()
                .also { client = it }
        }
    }

    fun cancelByTag(tag: Any) {
        val okClient = client ?: return
        for (call in okClient.dispatcher.queuedCalls()) {
            if (call.request().tag() == tag) call.cancel()
        }
        for (call in okClient.dispatcher.runningCalls()) {
            if (call.request().tag() == tag) call.cancel()
        }
    }

    fun execute(
        requestNetwork: RequestNetwork, method: String, url: String, tag: String?,
        requestListener: RequestNetwork.RequestListener
    ) {
        val reqBuilder = Request.Builder()
        val headerBuilder = Headers.Builder()

        val headers = requestNetwork.headers
        if (headers != null && !headers.isEmpty()) {
            for (key in headers.keys) {
                if (key != null) {
                    val value = headers[key]
                    if (value != null) {
                        headerBuilder.add(key, value.toString())
                    }
                }
            }
        }

        try {
            if (requestNetwork.requestType == REQUEST_PARAM) {
                if (method == GET) {
                    val httpBuilder: HttpUrl.Builder?

                    try {
                        httpBuilder = url.toHttpUrl().newBuilder()
                    } catch (e: IllegalArgumentException) {
                        throw IllegalArgumentException("unexpected url: $url", e)
                    }

                    val params = requestNetwork.params
                    if (params != null && !params.isEmpty()) {
                        for (key in params.keys) {
                            if (key != null) {
                                val value = params[key]
                                if (value != null) {
                                    httpBuilder.addQueryParameter(key, value.toString())
                                }
                            }
                        }
                    }

                    reqBuilder.url(httpBuilder.build()).headers(headerBuilder.build()).get()
                } else {
                    val formBuilder = FormBody.Builder()
                    val params = requestNetwork.params
                    if (params != null && !params.isEmpty()) {
                        for (key in params.keys) {
                            if (key != null) {
                                val value = params[key]
                                if (value != null) {
                                    formBuilder.add(key, value.toString())
                                }
                            }
                        }
                    }

                    val reqBody: RequestBody = formBuilder.build()

                    reqBuilder.url(url).headers(headerBuilder.build()).method(method, reqBody)
                }
            } else {
                if (method == GET) {
                    reqBuilder.url(url).headers(headerBuilder.build()).get()
                } else {
                    val reqBody = RequestBody.create(
                        "application/json".toMediaTypeOrNull(),
                        Gson().toJson(requestNetwork.params)
                    )
                    reqBuilder.url(url).headers(headerBuilder.build()).method(method, reqBody)
                }
            }

            if (!tag.isNullOrEmpty()) {
                reqBuilder.tag(tag)
            }
            val req = reqBuilder.build()

            getOkHttpClient().newCall(req).enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (call.isCanceled()) return
                    mainHandler.post {
                        try {
                            requestListener.onErrorResponse(tag, e.message)
                        } catch (err: Exception) {
                            Log.e("RequestNetwork", "Error delivering failure callback", err)
                        }
                    }
                }

                @Throws(IOException::class)
                override fun onResponse(call: Call, response: Response) {
                    response.use { res ->
                        val responseBody = try {
                            res.body?.string()?.trim { it <= ' ' }
                        } catch (e: Exception) {
                            Log.e("RequestNetwork", "Error reading response body", e)
                            null
                        }

                        if (!res.isSuccessful) {
                            mainHandler.post {
                                try {
                                    requestListener.onErrorResponse(
                                        tag,
                                        "HTTP ${res.code}: ${res.message}"
                                    )
                                } catch (e: Exception) {
                                    Log.e("RequestNetwork", "Error delivering error callback", e)
                                }
                            }
                            return
                        }

                        val headerMap = HashMap<String?, Any?>()
                        try {
                            val headers = res.headers
                            for (name in headers.names()) {
                                headerMap[name] = headers.get(name) ?: "null"
                            }
                        } catch (e: Exception) {
                            Log.e("RequestNetwork", "Error reading response headers", e)
                        }

                        mainHandler.post {
                            try {
                                requestListener.onResponse(tag, responseBody, headerMap)
                            } catch (e: Exception) {
                                Log.e("RequestNetwork", "Error delivering response callback", e)
                            }
                        }
                    }
                }
            })
        } catch (e: Exception) {
            mainHandler.post {
                try {
                    requestListener.onErrorResponse(tag, e.message)
                } catch (err: Exception) {
                    Log.e("RequestNetwork", "Error delivering sync failure callback", err)
                }
            }
        }
    }

    companion object {
        const val GET: String = "GET"
        const val POST: String = "POST"
        const val PUT: String = "PUT"
        const val DELETE: String = "DELETE"

        const val REQUEST_PARAM: Int = 0
        const val REQUEST_BODY: Int = 1

        private const val SOCKET_TIMEOUT = 15000
        private const val READ_TIMEOUT = 25000

        @Volatile
        private var mInstance: RequestNetworkController? = null

        val instance: RequestNetworkController
            get() {
                mInstance?.let { return it }
                return synchronized(this) {
                    mInstance ?: RequestNetworkController().also { mInstance = it }
                }
            }
    }
}
