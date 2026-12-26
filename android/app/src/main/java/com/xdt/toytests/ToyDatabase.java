package com.xdt.toytests;

import androidx.annotation.NonNull;
import androidx.room.Dao;
import androidx.room.Database;
import androidx.room.Entity;
import androidx.room.Insert;
import androidx.room.Query;
import androidx.room.RoomDatabase;

import java.util.List;

/**
 * 用 Room 事务切换整库。当前库、上一次导入前的库和随包发布的原题各自独立，
 * 不把上一次备份或版本比对数据递归写进导出文件。
 */
@Database(entities = ToyDatabase.Part.class, version = 1, exportSchema = false)
public abstract class ToyDatabase extends RoomDatabase {
    /** 用法：仓库读写时取得分块接口。无参数，返回当前数据库的访问对象。 */
    public abstract Parts parts();

    // 使用较小的二进制分块，避免长对话累积后整份 JSON 超过单行游标容量。
    @Entity(tableName = "parts", primaryKeys = {"slot", "position"})
    public static class Part {
        @NonNull public String slot;
        public int position;
        @NonNull public byte[] body;

        /** 用法：保存时构造分块。slot 是用途，position 为从零开始的序号，body 为原始字节。无返回值。 */
        public Part(@NonNull String slot, int position, @NonNull byte[] body) {
            this.slot = slot;
            this.position = position;
            this.body = body;
        }
    }

    @Dao
    public interface Parts {
        /** 用法：读取 slot 指定的数据。返回按顺序排列的分块，没有内容则返回空列表。 */
        @Query("SELECT * FROM parts WHERE slot = :slot ORDER BY position")
        List<Part> read(String slot);

        /** 用法：传入本机用途前缀 prefix，返回相应数据槽名。仅枚举首块，不载入大段正文。 */
        @Query("SELECT slot FROM parts WHERE position = 0 AND instr(slot, :prefix) = 1")
        List<String> localSlots(String prefix);

        /** 用法：查询 slot 对应的库是否存在。返回是否至少有一块。 */
        @Query("SELECT EXISTS(SELECT 1 FROM parts WHERE slot = :slot)")
        boolean exists(String slot);

        /** 用法：在写入事务内清除 slot 指定的旧分块。无返回值。 */
        @Query("DELETE FROM parts WHERE slot = :slot")
        void clear(String slot);

        /** 用法：在同一事务内保存 part 对应的新分块。无返回值，遇到重复位置时回滚。 */
        @Insert
        void add(Part part);

        /** 用法：整库导入前传入源槽 source 和已清空的目标槽 target。无返回值，原样复制所有分块。 */
        @Query("INSERT INTO parts SELECT :target, position, body FROM parts WHERE slot = :source")
        void copy(String source, String target);
    }
}
