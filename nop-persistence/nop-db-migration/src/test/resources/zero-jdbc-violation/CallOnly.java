class CallOnly {
    void apply(Object jdbcTemplate) {
        jdbcTemplate.runWithConnection(connection -> connection);
    }
}
