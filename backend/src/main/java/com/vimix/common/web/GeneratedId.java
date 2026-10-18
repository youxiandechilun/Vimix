package com.vimix.common.web;

/** MyBatis 自增主键回填容器：Mapper 使用 keyProperty="key.id"。 */
public final class GeneratedId {

    private Long id;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public long value() {
        if (id == null) {
            throw new IllegalStateException("自增主键未回填");
        }
        return id;
    }
}
