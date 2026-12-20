package app.aura.home;

import static org.junit.Assert.assertEquals;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 30, application = android.app.Application.class)
public class JumpBackTest {
    private static final long MIN = 60_000, LONG = 120 * MIN;
    private long now = 1_000_000;

    private void at(long place, float rate) {
        JumpBack.seen("app", "Film", LONG, place, rate, now);
    }

    private long back() {
        return JumpBack.place("app", "Film", LONG, now);
    }

    @Before
    public void fresh() {
        JumpBack.seen("other", "", 1, 0, 0, 0);
    }

    @Test
    public void playingPausingAndTenSecondsAreNoJumps() {
        at(30 * MIN, 1);
        now += 10 * MIN;
        at(40 * MIN, 0);
        now += 60 * MIN;
        at(40 * MIN, 1);
        at(40 * MIN + 30_000, 1);
        at(40 * MIN + 10_000, 1);
        assertEquals(-1, back());
    }

    @Test
    public void standingStillForAWhileIsNoJumpBack() {
        at(30 * MIN, 1);
        now += 5 * MIN;
        // it loaded the whole time, or an advert had its own clock, and said nothing
        at(30 * MIN + 2_000, 1);
        assertEquals(-1, back());
    }

    @Test
    public void aSearchForAPlaceGoesBackToItsBeginning() {
        at(43 * MIN, 1);
        now += 12_000;
        at(60 * MIN, 1);
        assertEquals(43 * MIN + 12_000, back());
        now += 8_000;
        at(80 * MIN, 1);
        assertEquals(43 * MIN + 12_000, back());
        // a new one later
        now += MIN;
        at(10 * MIN, 1);
        assertEquals(80 * MIN, back());
    }

    @Test
    public void offeredForAWhileAndOnlyForTheSameFilm() {
        at(43 * MIN, 1);
        at(5 * MIN, 1);
        assertEquals(43 * MIN, back());
        assertEquals(-1, JumpBack.place("app", "Other", LONG, now));
        now += JumpBack.OFFER_MS;
        assertEquals(-1, back());
    }

    @Test
    public void goneOnceItIsBackThere() {
        at(43 * MIN, 1);
        at(90 * MIN, 1);
        now += 5_000;
        at(43 * MIN, 1);
        assertEquals(-1, back());
    }

    @Test
    public void theWayBackIsNoJumpItself() {
        at(43 * MIN, 1);
        at(90 * MIN, 1);
        now += 2_000;
        JumpBack.taken(now);
        assertEquals(-1, back());
        // one last word from where it was, then it's there
        now += 300;
        at(90 * MIN + 2_300, 1);
        now += 700;
        at(43 * MIN, 1);
        now += 5_000;
        at(43 * MIN + 5_000, 1);
        assertEquals(-1, back());
    }

    @Test
    public void goingOnWhereItWasLeftIsNoJump() {
        at(0, 1);
        now += 3_000;
        at(50 * MIN, 1);
        assertEquals(-1, back());
    }
}
