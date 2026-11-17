def pytest_configure(config):
    config.addinivalue_line("markers", "integration: requires AI_DB_TEST_DSN")
