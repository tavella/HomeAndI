package es.zombielawng.nom.homeandi.data.remote

import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.POST
import retrofit2.http.PUT

import retrofit2.http.Path

interface HomeAndIApiService {

    @POST("v1/chat/completions")
    suspend fun createChatCompletion(
        @Body request: ChatCompletionRequest
    ): Response<ChatCompletionResponse>

    @GET("v1/models")
    suspend fun getModels(): Response<ModelListResponse>

    @POST("api/v1/models/load")
    suspend fun loadModelLmStudio(
        @Body request: ModelLoadRequest
    ): Response<Unit>

    @POST("api/v1/models/unload")
    suspend fun unloadModelLmStudio(
        @Body request: ModelUnloadRequest
    ): Response<Unit>

    @POST("admin/api/models/{model_id}/load")
    suspend fun loadModelOmlx(
        @Path(value = "model_id", encoded = true) modelId: String
    ): Response<Unit>

    @POST("admin/api/models/{model_id}/unload")
    suspend fun unloadModelOmlx(
        @Path(value = "model_id", encoded = true) modelId: String
    ): Response<Unit>

    @GET("v1/models/status")
    suspend fun getModelsStatus(): Response<com.google.gson.JsonElement>

    @DELETE("admin/api/models/{model_id}")
    suspend fun deleteModelOmlx(
        @Path(value = "model_id", encoded = true) modelId: String
    ): Response<Unit>

    @DELETE("v1/models/{model_id}")
    suspend fun deleteModel(
        @Path(value = "model_id", encoded = true) modelId: String
    ): Response<Unit>

    // ---------------------------------------------------------------------
    // Phase 6.1: oMLX fallback ladders (iOS HomeAIClient.executeModelAction /
    // deleteModel parity). All ladder calls POST a {"model": <targetId>} body
    // and are invoked in variant order by ChatRepository's ladder executor.
    // ---------------------------------------------------------------------

    /** Load/unload ladder variant 1 (iOS primary): POST v1/models/{id}/{action}. */
    @POST("v1/models/{model_id}/load")
    suspend fun loadModelV1Path(
        @Path(value = "model_id", encoded = true) modelId: String,
        @Body request: ModelLoadRequest
    ): Response<Unit>

    @POST("v1/models/{model_id}/unload")
    suspend fun unloadModelV1Path(
        @Path(value = "model_id", encoded = true) modelId: String,
        @Body request: ModelLoadRequest
    ): Response<Unit>

    /** Ladder variant 2: POST v1/models/{action} (action-level, no id in path). */
    @POST("v1/models/load")
    suspend fun loadModelV1Action(@Body request: ModelLoadRequest): Response<Unit>

    @POST("v1/models/unload")
    suspend fun unloadModelV1Action(@Body request: ModelLoadRequest): Response<Unit>

    /** Ladder variant 3: POST api/v1/models/{action}. Body is {"model": id}
     *  (ModelLoadRequest doubles as the generic action body), unlike the
     *  LM Studio unload above which posts {"instance_id": ...}. */
    @POST("api/v1/models/load")
    suspend fun loadModelApiV1Action(@Body request: ModelLoadRequest): Response<Unit>

    @POST("api/v1/models/unload")
    suspend fun unloadModelApiV1Action(@Body request: ModelLoadRequest): Response<Unit>

    /** Ladder variant 4: POST api/models/{id}/{action}. */
    @POST("api/models/{model_id}/load")
    suspend fun loadModelApiPath(
        @Path(value = "model_id", encoded = true) modelId: String,
        @Body request: ModelLoadRequest
    ): Response<Unit>

    @POST("api/models/{model_id}/unload")
    suspend fun unloadModelApiPath(
        @Path(value = "model_id", encoded = true) modelId: String,
        @Body request: ModelLoadRequest
    ): Response<Unit>

    /** Delete ladder fallbacks (iOS order preserved by the repository). */
    @DELETE("admin/api/hf/models/{model_id}")
    suspend fun deleteModelHf(
        @Path(value = "model_id", encoded = true) modelId: String
    ): Response<Unit>

    @DELETE("v1/models/{model_id}/delete")
    suspend fun deleteModelV1Delete(
        @Path(value = "model_id", encoded = true) modelId: String
    ): Response<Unit>

    @DELETE("v1/models/delete")
    suspend fun deleteModelV1DeleteAction(): Response<Unit>

    @DELETE("api/v1/models/{model_id}")
    suspend fun deleteModelApiV1(
        @Path(value = "model_id", encoded = true) modelId: String
    ): Response<Unit>

    // ---------------------------------------------------------------------
    // Phase 6.2/6.3: oMLX per-model settings + profiles (iOS
    // updateModelSettings / fetchModelProfiles / applyModelProfile /
    // resetModelSettings parity).
    // ---------------------------------------------------------------------

    @PUT("admin/api/models/{model_id}/settings")
    suspend fun updateModelSettings(
        @Path(value = "model_id", encoded = true) modelId: String,
        @Body settings: OmlxModelSettings
    ): Response<OmlxUpdateSettingsResponse>

    @POST("admin/api/models/{model_id}/settings/reset")
    suspend fun resetModelSettings(
        @Path(value = "model_id", encoded = true) modelId: String
    ): Response<OmlxUpdateSettingsResponse>

    @GET("admin/api/models/{model_id}/profiles")
    suspend fun fetchModelProfiles(
        @Path(value = "model_id", encoded = true) modelId: String
    ): Response<OmlxProfilesResponse>

    @POST("admin/api/models/{model_id}/profiles/{profile_name}/apply")
    suspend fun applyModelProfile(
        @Path(value = "model_id", encoded = true) modelId: String,
        @Path(value = "profile_name", encoded = true) profileName: String
    ): Response<OmlxUpdateSettingsResponse>
}