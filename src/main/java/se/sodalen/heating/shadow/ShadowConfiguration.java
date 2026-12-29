package se.sodalen.heating.shadow;

/** Talar om för Spring hur klienten och tjänsten skapas. */
public class ShadowConfiguration {

    public ShadowDataSource dataSource(ShadowProperties properties) {
        return null;
    }

    public ShadowService shadowService(ShadowDataSource dataSource) {
        return null;
    }
}
