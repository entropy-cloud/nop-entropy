class LambdaParameter {
    void apply() {
        java.util.function.Function<Connection, Object> function = (Connection connection) -> connection;
    }
}
