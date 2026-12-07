package com.skyd.podaura.model.db.dao

import androidx.room3.Dao
import androidx.room3.Delete
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import androidx.room3.Transaction
import androidx.room3.Upsert
import com.skyd.podaura.model.bean.article.ENCLOSURE_TABLE_NAME
import com.skyd.podaura.model.bean.article.EnclosureBean
import kotlinx.coroutines.flow.Flow

@Dao
interface EnclosureDao {
    @Query(
        """
        SELECT * from $ENCLOSURE_TABLE_NAME 
        WHERE ${EnclosureBean.ARTICLE_ID_COLUMN} = :articleId
        AND ${EnclosureBean.URL_COLUMN} = :url
        """
    )
    suspend fun queryEnclosureByLink(
        articleId: String,
        url: String?,
    ): EnclosureBean?

    @Transaction
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun innerUpdateEnclosure(enclosureBean: EnclosureBean)

    @Transaction
    @Upsert
    suspend fun upsert(enclosureBeanList: List<EnclosureBean>)

    @Transaction
    @Delete
    suspend fun deleteEnclosure(enclosureBean: EnclosureBean): Int

    @Transaction
    @Query("DELETE FROM $ENCLOSURE_TABLE_NAME WHERE ${EnclosureBean.ARTICLE_ID_COLUMN} LIKE :articleId")
    suspend fun deleteEnclosure(articleId: String): Int

    @Transaction
    @Query(
        """
        SELECT * FROM $ENCLOSURE_TABLE_NAME 
        WHERE ${EnclosureBean.ARTICLE_ID_COLUMN} LIKE :articleId
        """
    )
    fun getEnclosureList(articleId: String): Flow<List<EnclosureBean>>

    @Transaction
    @Query(
        "SELECT ${EnclosureBean.ARTICLE_ID_COLUMN} FROM $ENCLOSURE_TABLE_NAME " +
                "WHERE ${EnclosureBean.URL_COLUMN} = :path"
    )
    suspend fun getMediaArticleId(path: String): String?

    @Query(
        "SELECT ${EnclosureBean.ARTICLE_ID_COLUMN} FROM $ENCLOSURE_TABLE_NAME " +
                "WHERE ${EnclosureBean.URL_COLUMN} IN (:urls)"
    )
    suspend fun getArticleIdsByUrls(urls: List<String>): List<String>

    @Query("SELECT * FROM $ENCLOSURE_TABLE_NAME WHERE ${EnclosureBean.URL_COLUMN} IN (:urls)")
    suspend fun getEnclosuresByUrls(urls: List<String>): List<EnclosureBean>
}
