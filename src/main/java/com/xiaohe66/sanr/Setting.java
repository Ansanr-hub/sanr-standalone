package com.xiaohe66.sanr;

/** 设置项基类。GUI 认五种具体类型：Bool / Num（滑块）/ Button / Choice / ReadOnly。 */
public abstract class Setting<T> {

    public final String id;
    public final String name;
    public final String desc;
    public T value;
    /** 默认值（重置用） */
    public final T defaultValue;

    protected Setting(String id, String name, String desc, T def) {
        this.defaultValue = def;
        this.id = id;
        this.name = name;
        this.desc = desc;
        this.value = def;
    }

    public abstract String asString();

    public abstract void fromString(String s);

    /** 布尔开关 */
    public static final class Bool extends Setting<Boolean> {
        public Bool(String id, String name, String desc, boolean def) {
            super(id, name, desc, def);
        }

        @Override
        public String asString() {
            return Boolean.toString(this.value);
        }

        @Override
        public void fromString(String s) {
            this.value = Boolean.parseBoolean(s);
        }
    }

    /** 数值（滑块）。isInt=true 时按整数显示/取整。 */
    public static final class Num extends Setting<Double> {
        public final double min;
        public final double max;
        public final boolean isInt;

        public Num(String id, String name, String desc, double def,
                   double min, double max, boolean isInt) {
            super(id, name, desc, def);
            this.min = min;
            this.max = max;
            this.isInt = isInt;
        }

        public void set(double v) {
            double x = Math.max(this.min, Math.min(this.max, v));
            this.value = this.isInt ? (double) Math.round(x) : x;
        }

        /** 0~1 的进度，给滑块用 */
        public float ratio() {
            return (float) ((this.value - this.min) / Math.max(1.0E-6, this.max - this.min));
        }

        public String display() {
            return this.isInt
                ? Integer.toString((int) Math.round(this.value))
                : String.format(java.util.Locale.ROOT, "%.2f", this.value);
        }

        @Override
        public String asString() {
            return String.format(java.util.Locale.ROOT, "%.4f", this.value);
        }

        @Override
        public void fromString(String s) {
            try {
                set(Double.parseDouble(s));
            }
            catch (Throwable ignored) {
            }
        }
    }

    /**
     * 按钮：点一下执行一次动作，不保存状态、不参与配置。
     *
     * <p>独立版没有 Meteor 的 ButtonSetting，这里用「值恒为 false」的假设置项承载，
     * 点击走 {@link #action}，GUI 里画成一个按钮。
     */
    public static final class Button extends Setting<Boolean> {
        public final String label;
        public final Runnable action;

        public Button(String id, String name, String desc, String label, Runnable action) {
            super(id, name, desc, Boolean.FALSE);
            this.label = label;
            this.action = action;
        }

        public void press() {
            try {
                this.action.run();
            }
            catch (Throwable t) {
                System.out.println("[sanr] 按钮 " + this.id + " 执行失败: " + t);
            }
        }

        @Override
        public String asString() {
            return "false";
        }

        @Override
        public void fromString(String s) {
            // 按钮没有持久状态
        }
    }

    /**
     * 枚举：点击在几个选项之间循环。
     *
     * <p>独立版没有 EnumSetting，用整数索引 + 标签数组实现。
     */
    public static final class Choice extends Setting<Integer> {
        public final String[] labels;

        public Choice(String id, String name, String desc, int def, String... labels) {
            super(id, name, desc, def);
            this.labels = labels;
        }

        /** 当前显示的文字 */
        public String current() {
            int i = this.value == null ? 0 : this.value;
            if (i < 0 || i >= this.labels.length) i = 0;
            return this.labels[i];
        }

        /** 下一个（循环） */
        public void next() {
            int i = this.value == null ? 0 : this.value;
            this.value = (i + 1) % Math.max(1, this.labels.length);
        }

        /** 给源码里做判断用 */
        public boolean is(int index) {
            return this.value != null && this.value == index;
        }

        @Override
        public String asString() {
            return Integer.toString(this.value == null ? 0 : this.value);
        }

        @Override
        public void fromString(String s) {
            try {
                int i = Integer.parseInt(s);
                this.value = Math.max(0, Math.min(this.labels.length - 1, i));
            }
            catch (Throwable ignored) {
            }
        }
    }

    /**
     * 只读显示：值由 {@link #supplier} 实时提供，不保存、不可操作。
     */
    public static final class ReadOnly extends Setting<String> {
        public final java.util.function.Supplier<String> supplier;

        public ReadOnly(String id, String name, String desc,
                        java.util.function.Supplier<String> supplier) {
            super(id, name, desc, "");
            this.supplier = supplier;
        }

        public String read() {
            try {
                String s = this.supplier.get();
                return s == null ? "" : s;
            }
            catch (Throwable t) {
                return "读取失败";
            }
        }

        @Override
        public String asString() {
            return "";
        }

        @Override
        public void fromString(String s) {
            // 只读，不参与配置
        }
    }
}
