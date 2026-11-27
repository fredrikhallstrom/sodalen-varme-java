package se.sodalen.heating.house;

// Den inre slingans svar för en cykel (Pythons tupel från _inner_loop): ventilläget, tilloppsfelet
// (null när slingan inte reglerar) och Kp som gällde.
public record Inner(double position, Double error, double kp) {
}
