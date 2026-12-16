package com.enterprise.openfinance.consentauthorization.application;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class RedirectQueryTest {

    @Test
    void appendsToAUriWithoutQuery() {
        assertThat(RedirectQuery.append("https://tpp.example/cb", RedirectQuery.of("code", "abc", "state", "s-1")))
                .isEqualTo("https://tpp.example/cb?code=abc&state=s-1");
    }

    @Test
    void omitsABlankOrMissingStateAndKeepsAFragmentLast() {
        assertThat(RedirectQuery.append("https://tpp.example/cb#frag", RedirectQuery.of("code", "abc", "state", " ")))
                .isEqualTo("https://tpp.example/cb?code=abc#frag");
        assertThat(RedirectQuery.append("https://tpp.example/cb?", RedirectQuery.of("code", "abc", "state", null)))
                .isEqualTo("https://tpp.example/cb?code=abc");
    }

    @Test
    void percentEncodesEverythingButUnreservedCharacters() {
        assertThat(RedirectQuery.append("https://tpp.example/cb?a=1&", RedirectQuery.of("state", "é/~-._+")))
                .isEqualTo("https://tpp.example/cb?a=1&state=%C3%A9%2F~-._%2B");
    }
}
