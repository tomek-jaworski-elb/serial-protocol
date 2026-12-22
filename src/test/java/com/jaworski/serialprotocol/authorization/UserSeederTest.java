package com.jaworski.serialprotocol.authorization;

import com.jaworski.serialprotocol.repository.UserAccountRepository;
import com.jaworski.serialprotocol.resources.Resources;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;

/** The production default of the seed flag; the suite itself runs with it switched off. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ExtendWith(OutputCaptureExtension.class)
class UserSeederTest {

  private static final String DEFAULT_PASSWORD_WARNING = "was created with a default or empty password";

  @Autowired
  private UserSeeder seeder;
  @Autowired
  private UserAccountRepository repository;
  @Autowired
  private EntityManager entityManager;
  @Autowired
  private Resources resources;

  @Test
  @Transactional
  void withTheProductionDefaultTheSeededAccountsMustChangeTheirPassword() {
    entityManager.createNativeQuery("DELETE FROM app_user").executeUpdate();
    Object original = ReflectionTestUtils.getField(seeder, "mustChangePassword");
    ReflectionTestUtils.setField(seeder, "mustChangePassword", true);
    try {
      seeder.seed();
    } finally {
      ReflectionTestUtils.setField(seeder, "mustChangePassword", original);
    }

    assertThat(repository.findByUsername("user").orElseThrow().isMustChangePassword()).isTrue();
    assertThat(repository.findByUsername("admin").orElseThrow().isMustChangePassword()).isTrue();
  }

  @Test
  @Transactional
  void theDefaultPasswordsAreReportedByAccountAndVariable(CapturedOutput output) {
    entityManager.createNativeQuery("DELETE FROM app_user").executeUpdate();
    int before = output.getOut().length();
    seeder.seed();

    assertThat(output.getOut().substring(before))
        .contains("Account 'user' " + DEFAULT_PASSWORD_WARNING + "; set the SERVER_PASSWORD")
        .contains("Account 'admin' " + DEFAULT_PASSWORD_WARNING + "; set the SERVER_ADMIN_PASSWORD");
  }

  @Test
  @Transactional
  void aRealPasswordIsNeitherReportedNorLogged(CapturedOutput output) {
    entityManager.createNativeQuery("DELETE FROM app_user").executeUpdate();
    Object userPassword = ReflectionTestUtils.getField(resources, "serverPassword");
    Object adminPassword = ReflectionTestUtils.getField(resources, "serverAdminPassword");
    ReflectionTestUtils.setField(resources, "serverPassword", "Kept-Secret-User-1");
    ReflectionTestUtils.setField(resources, "serverAdminPassword", " ");
    // Only what this seed() prints: the context's own start-up seed may be in the same capture.
    int before = output.getOut().length();
    try {
      seeder.seed();
    } finally {
      ReflectionTestUtils.setField(resources, "serverPassword", userPassword);
      ReflectionTestUtils.setField(resources, "serverAdminPassword", adminPassword);
    }

    assertThat(output.getOut().substring(before))
        .doesNotContain("Kept-Secret-User-1")
        .doesNotContain("Account 'user' " + DEFAULT_PASSWORD_WARNING)
        .contains("Account 'admin' " + DEFAULT_PASSWORD_WARNING);
  }
}
