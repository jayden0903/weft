package weft;

import org.junit.platform.suite.api.ConfigurationParameter;
import org.junit.platform.suite.api.SelectPackages;
import org.junit.platform.suite.api.Suite;
import org.junit.platform.suite.api.SuiteDisplayName;

/** Weft's own tests. The build runs suites only, and those of Paper look for tests below org.bukkit and io.papermc. */
@Suite // fails if it finds no tests
@SuiteDisplayName("Test suite for the classes of Weft")
@SelectPackages("weft")
@ConfigurationParameter(key = "TestSuite", value = "Normal")
public class WeftTestSuite {
}
