package com.fitfam.api.nutrition;

import java.util.List;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.fitfam.api.auth.AuthenticatedUser;
import com.fitfam.api.nutrition.Models.Menu;

/** Menu suggestions for the signed-in customer. The customer's id always comes from the session, never the request. */
@RestController
@RequestMapping("/me/nutrition")
public class NutritionController {

	public record ConsentRequest(String version) {
	}

	public record PantryRequest(List<Long> foodIds, List<Long> excludedBasics) {
	}

	public record DislikesRequest(List<Long> foodIds) {
	}

	public record TextRequest(String text) {
	}

	public record GenerateRequest(String goal, int meals) {
	}

	public record RemoveRequest(long foodId, String reason) {
	}

	public record FavoriteRequest(boolean favorite) {
	}

	private final NutritionService nutrition;

	public NutritionController(NutritionService nutrition) {
		this.nutrition = nutrition;
	}

	@GetMapping
	public NutritionService.Overview overview(@AuthenticationPrincipal AuthenticatedUser user) {
		return nutrition.overview(user);
	}

	@PostMapping("/consent")
	public NutritionService.Overview consent(@AuthenticationPrincipal AuthenticatedUser user,
			@RequestBody ConsentRequest request) {
		return nutrition.consent(user, request.version());
	}

	@PutMapping("/profile")
	public NutritionService.Overview profile(@AuthenticationPrincipal AuthenticatedUser user,
			@RequestBody NutritionService.ProfileRequest request) {
		return nutrition.saveProfile(user, request);
	}

	@GetMapping("/foods")
	public List<NutritionService.FoodDto> foods(@AuthenticationPrincipal AuthenticatedUser user,
			@RequestParam(required = false) String q, @RequestParam(required = false) String category) {
		return nutrition.search(user, q, category);
	}

	@PostMapping("/foods/request")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void requestFood(@AuthenticationPrincipal AuthenticatedUser user, @RequestBody TextRequest request) {
		nutrition.requestFood(user, request.text());
	}

	@GetMapping("/pantry")
	public NutritionService.PantryDto pantry(@AuthenticationPrincipal AuthenticatedUser user) {
		return nutrition.pantry(user);
	}

	@PutMapping("/pantry")
	public NutritionService.PantryDto savePantry(@AuthenticationPrincipal AuthenticatedUser user,
			@RequestBody PantryRequest request) {
		return nutrition.savePantry(user, request.foodIds(), request.excludedBasics());
	}

	@GetMapping("/dislikes")
	public List<NutritionService.FoodDto> dislikes(@AuthenticationPrincipal AuthenticatedUser user) {
		return nutrition.dislikes(user);
	}

	@PutMapping("/dislikes")
	public List<NutritionService.FoodDto> saveDislikes(@AuthenticationPrincipal AuthenticatedUser user,
			@RequestBody DislikesRequest request) {
		return nutrition.saveDislikes(user, request.foodIds());
	}

	@PostMapping("/pantry/parse")
	public NutritionService.ParseResult parse(@AuthenticationPrincipal AuthenticatedUser user,
			@RequestBody TextRequest request) {
		return nutrition.parse(user, request.text());
	}

	@PostMapping("/generate")
	public NutritionService.MenuResult generate(@AuthenticationPrincipal AuthenticatedUser user,
			@RequestBody GenerateRequest request) {
		return nutrition.generate(user, request.goal(), request.meals());
	}

	@GetMapping("/plan")
	public NutritionService.MenuResult latest(@AuthenticationPrincipal AuthenticatedUser user) {
		return nutrition.latest(user);
	}

	@PostMapping("/plans/{id}/meals/{position}/swap")
	public NutritionService.MenuResult swap(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID id,
			@PathVariable int position) {
		return nutrition.swapMeal(user, id, position);
	}

	@PostMapping("/plans/{id}/remove")
	public NutritionService.MenuResult remove(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID id,
			@RequestBody RemoveRequest request) {
		return nutrition.removeFood(user, id, request.foodId(), request.reason());
	}

	@GetMapping("/favorites")
	public List<Menu> favorites(@AuthenticationPrincipal AuthenticatedUser user) {
		return nutrition.favorites(user);
	}

	@PutMapping("/plans/{id}/favorite")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void favorite(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID id,
			@RequestBody FavoriteRequest request) {
		nutrition.setFavorite(user, id, request.favorite());
	}
}
